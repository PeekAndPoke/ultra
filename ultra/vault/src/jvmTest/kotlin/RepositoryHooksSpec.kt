package io.peekandpoke.ultra.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.time.Duration.Companion.milliseconds

class RepositoryHooksSpec : StringSpec({

    // Hooks.empty /////////////////////////////////////////////////////////////////////////////////

    "Hooks.empty has no hooks of any kind" {
        val hooks = Repository.Hooks.empty<String>()

        hooks.onBeforeSave.shouldBeEmpty()
        hooks.onAfterSave.shouldBeEmpty()
        hooks.onAfterDelete.shouldBeEmpty()
    }

    // Hooks.of ////////////////////////////////////////////////////////////////////////////////////

    "Hooks.of with OnBeforeSave hook categorizes correctly" {
        val hook = object : Repository.Hooks.OnBeforeSave<String> {
            override fun <X : String> onBeforeSave(repo: Repository<String>, storable: Storable<String>): Storable<X> {
                @Suppress("UNCHECKED_CAST")
                return storable as Storable<X>
            }
        }

        val hooks = Repository.Hooks.of(hook)

        hooks.onBeforeSave shouldHaveSize 1
        hooks.onAfterSave.shouldBeEmpty()
        hooks.onAfterDelete.shouldBeEmpty()
    }

    "Hooks.of with OnAfterSave hook categorizes correctly" {
        val hook = object : Repository.Hooks.OnAfterSave<String> {
            override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {}
        }

        val hooks = Repository.Hooks.of(hook)

        hooks.onBeforeSave.shouldBeEmpty()
        hooks.onAfterSave shouldHaveSize 1
        hooks.onAfterDelete.shouldBeEmpty()
    }

    "Hooks.of with OnAfterDelete hook categorizes correctly" {
        val hook = object : Repository.Hooks.OnAfterDelete<String> {
            override suspend fun <X : String> onAfterDelete(repo: Repository<String>, deleted: Stored<X>) {}
        }

        val hooks = Repository.Hooks.of(hook)

        hooks.onBeforeSave.shouldBeEmpty()
        hooks.onAfterSave.shouldBeEmpty()
        hooks.onAfterDelete shouldHaveSize 1
    }

    // Hooks.plus //////////////////////////////////////////////////////////////////////////////////

    "Hooks.plus(hook) appends a single hook" {
        val hooks = Repository.Hooks.empty<String>()

        val hook = object : Repository.Hooks.OnAfterSave<String> {
            override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {}
        }

        val combined = hooks.plus(hook)

        combined.onAfterSave shouldHaveSize 1
        combined.onBeforeSave.shouldBeEmpty()
    }

    "Hooks.plus(other) merges two Hooks instances" {
        val hook1 = object : Repository.Hooks.OnBeforeSave<String> {
            override fun <X : String> onBeforeSave(repo: Repository<String>, storable: Storable<String>): Storable<X> {
                @Suppress("UNCHECKED_CAST")
                return storable as Storable<X>
            }
        }

        val hook2 = object : Repository.Hooks.OnBeforeSave<String> {
            override fun <X : String> onBeforeSave(repo: Repository<String>, storable: Storable<String>): Storable<X> {
                @Suppress("UNCHECKED_CAST")
                return storable as Storable<X>
            }
        }

        val hooks1 = Repository.Hooks.of(hook1)
        val hooks2 = Repository.Hooks.of(hook2)
        val combined = hooks1.plus(hooks2)

        combined.onBeforeSave shouldHaveSize 2
    }

    // applyOnBeforeSaveHooks //////////////////////////////////////////////////////////////////////

    "applyOnBeforeSaveHooks with no hooks returns original storable" {
        val hooks = Repository.Hooks.empty<String>()
        val storable = New("hello")
        val repo = TestHooksRepo()

        val result = hooks.applyOnBeforeSaveHooks(repo, storable)

        result.resolve() shouldBe "hello"
    }

    "applyOnBeforeSaveHooks applies hooks in order" {
        val hook = object : Repository.Hooks.OnBeforeSave<String> {
            override fun <X : String> onBeforeSave(repo: Repository<String>, storable: Storable<String>): Storable<X> {
                @Suppress("UNCHECKED_CAST")
                return storable.withValue(storable.valueInternal.uppercase()) as Storable<X>
            }
        }

        val hooks = Repository.Hooks.of(hook)
        val storable = New("hello")
        val repo = TestHooksRepo()

        val result = hooks.applyOnBeforeSaveHooks(repo, storable)

        result.resolve() shouldBe "HELLO"
    }

    // applyOnAfterSaveHooks / applyOnAfterDeleteHooks: one failing hook does not stop the others ///////

    "a throwing after-save hook does not stop the later ones, and the log names the hook's class" {
        val log = CapturingHookLog()
        val later = RecordingAfterSave()
        val hooks = Repository.Hooks.of(ThrowingAfterSave(), later)
        val stored = Stored(value = "hello", _id = "test_hooks/1", _key = "1")

        VaultHookScope.Inline(log).runHook("test_hooks.onAfterSave") {
            hooks.applyOnAfterSaveHooks(TestHooksRepo(), stored)
        }

        later.received shouldBe listOf("hello")
        log.lines.single() shouldContain ThrowingAfterSave::class.java.name
    }

    "a throwing after-delete hook does not stop the later ones, and the log names the hook's class" {
        val log = CapturingHookLog()
        val later = RecordingAfterDelete()
        val hooks = Repository.Hooks.of(ThrowingAfterDelete(), later)
        val stored = Stored(value = "gone", _id = "test_hooks/1", _key = "1")

        VaultHookScope.Inline(log).runHook("test_hooks.onAfterDelete") {
            hooks.applyOnAfterDeleteHooks(TestHooksRepo(), stored)
        }

        later.received shouldBe listOf("gone")
        log.lines.single() shouldContain ThrowingAfterDelete::class.java.name
    }

    "every failing after-save hook is reported, each by its class" {
        val log = CapturingHookLog()
        val hooks = Repository.Hooks.of(ThrowingAfterSave(), RecordingAfterSave(), OtherThrowingAfterSave())
        val stored = Stored(value = "hello", _id = "test_hooks/1", _key = "1")

        VaultHookScope.Inline(log).runHook("test_hooks.onAfterSave") {
            hooks.applyOnAfterSaveHooks(TestHooksRepo(), stored)
        }

        log.lines.single() shouldContain ThrowingAfterSave::class.java.name
        log.lines.single() shouldContain OtherThrowingAfterSave::class.java.name
    }

    "an after-save hook's own timeout is contained like any failure, the later hooks still run" {
        val later = RecordingAfterSave()
        val timingOut = object : Repository.Hooks.OnAfterSave<String> {
            override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
                withTimeout(1.milliseconds) { awaitCancellation() }
            }
        }
        val hooks = Repository.Hooks.of(timingOut, later)
        val stored = Stored(value = "hello", _id = "test_hooks/1", _key = "1")

        VaultHookScope.Inline(CapturingHookLog()).runHook("test_hooks.onAfterSave") {
            hooks.applyOnAfterSaveHooks(TestHooksRepo(), stored)
        }

        later.received shouldBe listOf("hello")
    }

    "a cancelled caller stops the remaining after-save hooks, and the cancellation propagates" {
        val later = RecordingAfterSave()
        val cancelling = object : Repository.Hooks.OnAfterSave<String> {
            override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
                currentCoroutineContext().cancel()
                awaitCancellation()
            }
        }
        val hooks = Repository.Hooks.of(cancelling, later)
        val stored = Stored(value = "hello", _id = "test_hooks/1", _key = "1")

        shouldThrow<CancellationException> {
            coroutineScope {
                async { hooks.applyOnAfterSaveHooks(TestHooksRepo(), stored) }.await()
            }
        }

        later.received.shouldBeEmpty()
    }

    "a hook failure before the caller is cancelled still reaches the log, with the cancellation warning" {
        val log = CapturingHookLog()
        lateinit var caller: Job
        // Cancels the caller of runHook, not only the hook's own coroutine
        val cancelling = object : Repository.Hooks.OnAfterSave<String> {
            override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
                caller.cancel()
                awaitCancellation()
            }
        }
        val hooks = Repository.Hooks.of(ThrowingAfterSave(), cancelling)
        val stored = Stored(value = "hello", _id = "test_hooks/1", _key = "1")

        shouldThrow<CancellationException> {
            coroutineScope {
                async {
                    caller = currentCoroutineContext().job
                    VaultHookScope.Inline(log).runHook("test_hooks.onAfterSave") {
                        hooks.applyOnAfterSaveHooks(TestHooksRepo(), stored)
                    }
                }.await()
            }
        }

        val line = log.lines.single()
        line shouldContain "WARNING: Vault hook 'test_hooks.onAfterSave' was cancelled before it completed"
        line shouldContain ThrowingAfterSave::class.java.name
    }

    "two operations cancelled with one shared cancellation each carry only their own hook failure" {
        // Without debug mode, coroutines hand the same CancellationException (the parent's root cause) to every
        // operation it cancels. Tests run with stack-trace recovery, which copies it per resume, so the hook throws
        // one shared instance itself.
        val shared = CancellationException("cancelled together")
        val cancelling = object : Repository.Hooks.OnAfterSave<String> {
            override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
                currentCoroutineContext().job.cancel()
                throw shared
            }
        }
        val stored = Stored(value = "hello", _id = "test_hooks/1", _key = "1")

        suspend fun operation(first: Repository.Hooks.OnAfterSave<String>): Throwable? {
            var caught: Throwable? = null

            runCatching {
                withContext(Job()) {
                    try {
                        Repository.Hooks.of(first, cancelling).applyOnAfterSaveHooks(TestHooksRepo(), stored)
                    } catch (e: CancellationException) {
                        caught = e
                    }
                }
            }

            return caught
        }

        val a = operation(ThrowingAfterSave()).shouldNotBeNull().allMessages()
        val b = operation(OtherThrowingAfterSave()).shouldNotBeNull().allMessages()

        a shouldContain "${ThrowingAfterSave::class.java.name} of"
        a shouldNotContain OtherThrowingAfterSave::class.java.name
        b shouldContain OtherThrowingAfterSave::class.java.name
        b shouldNotContain "${ThrowingAfterSave::class.java.name} of"
        shared.suppressed.toList().shouldBeEmpty()
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private class TestHooksRepo : Repository<String> {
    override val name: String = "test_hooks"
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

/** The messages of this error, its causes and its suppressed errors, as one string. */
private fun Throwable.allMessages(): String =
    (listOf(message.toString()) + listOfNotNull(cause?.allMessages()) + suppressed.map { it.allMessages() })
        .joinToString(" | ")

/**
 * Every line logged, with the messages of the error, its causes and its suppressed errors, as a real logger prints
 * them. Messages only: a stack frame of the hook would name its class whatever the message says. (Coroutines'
 * stack-trace recovery may hand over a copy of the error, whose cause is the original.)
 */
private class CapturingHookLog : Log {
    val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun Throwable.messages(): List<String> =
        listOf(message.toString()) + (cause?.messages() ?: emptyList()) + suppressed.flatMap { it.messages() }

    override fun log(level: LogLevel, message: String, error: Throwable?) {
        lines.add((listOf("$level: $message") + (error?.messages() ?: emptyList())).joinToString(" | "))
    }
}

private class ThrowingAfterSave : Repository.Hooks.OnAfterSave<String> {
    override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
        error("after-save hook blew up")
    }
}

private class OtherThrowingAfterSave : Repository.Hooks.OnAfterSave<String> {
    override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
        error("another after-save hook blew up")
    }
}

private class RecordingAfterSave : Repository.Hooks.OnAfterSave<String> {
    val received = mutableListOf<String>()

    override suspend fun <X : String> onAfterSave(repo: Repository<String>, stored: Stored<X>) {
        received.add(stored.value)
    }
}

private class ThrowingAfterDelete : Repository.Hooks.OnAfterDelete<String> {
    override suspend fun <X : String> onAfterDelete(repo: Repository<String>, deleted: Stored<X>) {
        error("after-delete hook blew up")
    }
}

private class RecordingAfterDelete : Repository.Hooks.OnAfterDelete<String> {
    val received = mutableListOf<String>()

    override suspend fun <X : String> onAfterDelete(repo: Repository<String>, deleted: Stored<X>) {
        received.add(deleted.value)
    }
}
