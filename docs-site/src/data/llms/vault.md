## Vault — Shared DBAL Foundation

### Overview {#vault-overview}

# Vault — Shared DBAL Foundation

The entity model and repository abstractions shared by Karango (ArangoDB) and Monko (MongoDB). Define your domain
classes
once, persist them in either database.

## What Vault Provides

- **Storable Hierarchy** — `Stored<T>`, `New<T>`, `Ref<T>` wrappers that keep database metadata out of your domain
  classes.
- **Repository Interface** — CRUD operations, lifecycle hooks, and entity caching.
- **Flow-Based Cursors** — `Cursor<T>` wraps a `Flow` and adds 29 suspend convenience extensions.
- **KSP Annotation** — `@Vault` triggers compile-time generation of type-safe property paths.

Vault is not a standalone library. It is the shared foundation used by
[Karango](https://peekandpoke.io/llms/karango.md) and [Monko](https://peekandpoke.io/llms/monko.md).
Karango, Monko and Funktor expose it, so you do not add it yourself.

---

### Storable Hierarchy {#vault-storable-hierarchy}

# Storable Hierarchy

Your data class is just data. Database metadata (`_id`, `_key`, `_rev`) lives in the wrapper, not in your class.

## The sealed base

`Storable<T>` is sealed. It defines two key operations:

```kotlin
sealed class Storable<out T> {
    suspend fun resolve(): T
    suspend operator fun invoke(): T  // shorthand for resolve()
}
```

Three concrete types represent different entity states:

| Type        | When to use                      | Has value?        | Has ID?                     |
|-------------|----------------------------------|-------------------|-----------------------------|
| `New<T>`    | Entity not yet persisted         | Yes               | Empty until inserted        |
| `Stored<T>` | Loaded from or saved to database | Yes               | Yes (`_id`, `_key`, `_rev`) |
| `Ref<T>`    | Lazy reference to another entity | Via `resolve()`   | Yes                         |

## New<T> -- entities before persistence

```kotlin
val newPerson = New(Person("Alice", 30))

// Or pass the value directly -- insert() wraps it
repo.insert(Person("Alice", 30))

// With an explicit key
repo.insert("alice-key", Person("Alice", 30))
```

## Stored<T> -- the main entity wrapper

`Stored<T>` is what you work with most. It wraps your data with database metadata:

```kotlin
val stored: Stored<Person> = repo.findById("persons/abc123")!!

// Access data
stored().name  // "Alice"
stored().age   // 30

// Access metadata
stored._id         // "persons/abc123"
stored._key        // "abc123"
stored._rev        // revision string
stored.collection  // "persons"

// Modify the value -- creates a new Stored with the same metadata
val updated = stored.modify { it.copy(age = 31) }

// Or use withValue for a direct replacement
val replaced = stored.withValue(Person("Bob", 25))
```

### Modify and save pattern

```kotlin
val person = repo.findById(id)!!
val updated = person.modify { it.copy(name = "Alice Smith") }
repo.save(updated)

// Save only if modified (compared with equals); a New is always inserted
repo.saveIfModified(person) { it.copy(name = "Alice Smith") }
```

## Ref<T> -- lazy entity references

`Ref<T>` points to another entity by ID. It is lazy by default -- the referenced value is loaded on demand via
`suspend fun resolve()` or `suspend operator fun invoke()`. There is no separate `LazyRef` -- lazy and eager
behavior is unified in `Ref`.

```kotlin
@Vault
data class Comment(
    val text: String,
    val author: Ref<Person>,
)

val comment: Stored<Comment> = repo.findById(commentId)!!
comment().author._id              // "persons/abc123" -- available immediately

// Resolve the referenced entity (suspend)
val person: Person = comment().author.resolve()
// Or use invoke shorthand
val person2: Person = comment().author()
```

Creating refs explicitly:

```kotlin
// Eager ref -- value already loaded
val eager: Ref<Person> = storedPerson.asRef
val eager2: Ref<Person> = Ref.eager(person, id, key, rev)

// Lazy ref -- resolved on demand
val lazy: Ref<Person> = Ref.lazy(id) { repo.findById(id)!! }
```

When serialized to the database, `Ref<T>` is stored as just the ID string. When deserialized, a lazy ref is created
and the entity is resolved on demand from the cache or database. That `resolve()` throws a `VaultException` when the
ID has no collection prefix, names a collection without a repository, has an empty key or a key with a slash, or
the document does not exist.

Equality for `Ref` is based on `_id` only. Two Refs with the same non-empty ID are equal regardless of their
resolution state; a Ref with an empty `_id` equals only itself.

---

### Cursor {#vault-cursor}

# Cursor

Queries return `Cursor<T>`, a Flow-based wrapper for result sets.

## Flow-based access

```kotlin
val cursor = repo.findAll()

cursor.count      // number of results returned
cursor.fullCount  // total count (when using pagination)
cursor.timeMs     // 0.0 unless VaultConfig(profile = true); then the time of query, fetching and
                  // (de)serialization, each counted once, the explain not in it. Read it after
                  // collecting: Karango's grows as the results are read.

// Stream results
cursor.asFlow(): Flow<T>

// Collect all results
cursor.toList(): List<T>  // suspend
```

## Suspend convenience extensions

Cursor provides 29 suspend convenience extensions (counting the predicate overloads of `first` and `firstOrNull`),
plus `cache()`. Each collects the cursor and returns a List, Map or value, never a Flow:

**Transform:** `map`, `mapNotNull`, `mapIndexed`, `flatMap`

**Filter:** `filter`, `filterNot`, `filterIsInstance`

**Find:** `firstOrNull`, `first`, `find`, `lastOrNull`

**Iterate:** `forEach`, `forEachIndexed`

**Test:** `any`, `none`, `all`

**Aggregate:** `fold`, `groupBy`, `associateBy`, `associate`, `partition`

**Order:** `sortedBy`, `sortedByDescending`

**Deduplicate:** `distinct`, `distinctBy`

The selectors of `sortedBy`, `sortedByDescending` and `distinctBy` are not suspend, so `it()` cannot be called in
them: select on metadata (`it._key`) or resolve first (`cursor.map { it() }.sortedBy { it.age }`).

**Slice:** `take`, `drop`

**Cache:** `cache()` (for `Cursor<Stored<T>>` -- caches entities in the EntityCache, unless written since the query
was sent)

```kotlin
val cursor = repo.findAll()

cursor.map { it().name }
cursor.filter { it().published }
cursor.firstOrNull()
cursor.groupBy { it().author }
cursor.forEach { stored -> println(stored().title) }
```

All cursor convenience methods are `suspend` functions. A cursor does not save memory: Karango buffers every result on
the first collection (so the cursor can be collected again), Monko hands over a list that is already loaded.

`filterIsInstance<R>()` checks the erased class only: on `Stored<Animal>` items use
`mapNotNull { it.castTyped<Animal.Dog>() }`.

---

### Repository Interface {#vault-repository}

# Repository Interface

The shared repository contract implemented by both Karango and Monko.

## CRUD operations

```kotlin
repo.findAll()                     // Cursor<Stored<T>>
repo.findById(id)                  // Stored<T>?
repo.insert(value)                 // Stored<T>
repo.insert(key, value)            // Stored<T> with explicit key
repo.save(stored)                  // Stored<T>
repo.remove(stored)                // remove by entity
repo.remove(id)                    // remove by ID
repo.removeAll()                   // remove all documents
```

`findById`, `remove` and `insert(key, value)` take an id (`"persons/abc123"`) or a bare key (`"abc123"`). An id of
another collection (`"orders/abc123"` given to the persons repository) finds nothing, and `remove` removes nothing
(count 0). A write refuses it: `insert` and `batchInsert` of an id or key of another collection throw
`IllegalArgumentException`. `save` and `remove(entity)` take a `Stored` whose `_id` is exactly
`"<repository name>/<_key>"` and refuse any other. A new key never contains a slash: an id with more than one finds
nothing, and a write or remove given one throws. The same on Karango and Monko.

A remove returns a `RemoveResult` whose `count` is the number of documents actually removed. A count of 0 means the
document was already gone. Every other database error is thrown, including a lock conflict with another transaction,
so a delete that did not happen is never reported as done.

## Lifecycle hooks

Hooks run during entity lifecycle events. Three hook interfaces:

| Hook            | Trigger                                  | Can modify entity? |
|-----------------|------------------------------------------|--------------------|
| `OnBeforeSave`  | Before insert or save                    | Yes                |
| `OnAfterSave`   | After insert or save                     | No (read-only)     |
| `OnAfterDelete` | After remove(entity) deleted the entity  | No (read-only)     |

### Hook execution order

- **insert()**: OnBeforeSave -> persist -> OnAfterSave
- **save()**: OnBeforeSave -> persist -> OnAfterSave
- **remove(entity)**: delete -> OnAfterDelete, only when something was deleted (removing an entity that is already
  gone runs none; `remove(idOrKey)` and `removeAll()` run no hooks)
- **batchInsert()** (Karango, or a Monko repository through `insertMany`): OnBeforeSave (each) -> persist all ->
  OnAfterSave (each)

OnAfterSave and OnAfterDelete run through the driver's `VaultHookScope`. A driver you construct yourself awaits them
(`VaultHookScope.Inline`). A driver from the Kontainer module gets `DeferredVaultHookScope`, which runs them inline
until something binds it to an application scope. Funktor binds it at app start, so in a Funktor app they run in the
background, and a read right after a save may not yet see what a hook writes. In the background the hooks of one
write still run in order, but those of different writes, including the entities of one batch insert, may run in any
order. Hook failures are logged, never thrown. Each hook is contained on its own: one that throws does not stop the
later ones, and the log names its class.

Hooks that trigger hooks are bounded in depth, in both scopes. A hook fired from inside another hook (an after-save
hook that saves into its own repository, or two repositories whose hooks save into each other) runs one level deeper.
Past the limit the hook is skipped and an ERROR is logged; the write that fired it still succeeds. The limit is 5,
set with `VaultConfig(maxHookDepth = ...)` or `funktor.vault.maxHookDepth` in a Funktor app config. It bounds depth,
not fan-out: one hook that saves many entities is not limited by it. The depth travels in the hook's coroutine, so
work a hook hands off outside it (another scope, an injected application scope, a background job, `runBlocking`)
starts again at depth 1 and is not bounded.

### Hook check at app start

Some hooks belong to a marker interface on the entity: `Timestamped` needs `TimestampedHook`, `TimestampedMillis`
needs `TimestampedMillisHook`. `Database.validateHooks()` checks the stored type of every repository against these
pairs, including markers inherited through a super type, and returns a report without changing anything. A marker
whose hook is not mounted is an error; a hook mounted on a repository whose entity lacks the marker is a warning.
Polymorphic children of the stored type are not checked.

There is no opt-out. A repository storing a marked entity without the built-in hook does not start, also when it
stamps the fields another way or on purpose not at all. To use a different mechanism, roll your own: a repository
that does not expose its hooks (`getHooks()` returns null, the default for a custom `Repository` implementation) is
not checked. When its stored type carries a marker, the check logs a warning that the hook cannot be verified.
Karango and Monko repositories expose their hooks.

A Funktor app with the cluster module runs the check at start, before the repositories are ensured. An error, or a
check that cannot run, stops the start with an `AppStartException`; an error names the repository, the stored type
and the missing hook:

```text
The app cannot start, 1 error(s) found at start:
  - [Repository hook check] Repository 'events' (com.example.EventsRepo) stores com.example.Event, which implements Timestamped, but TimestampedHook is not mounted, so it never runs. Mount TimestampedHook in the repository's hooks.
```

Warnings are logged. Your own marker joins the check through a `HookMarkers` registered in the Kontainer, as a
singleton without constructor dependencies:

```kotlin
class AuditHookMarkers : HookMarkers {
    override val pairs = listOf(
        HookMarkerPair(marker = Audited::class, hookName = "AuditHook") { it is AuditHook<*> },
    )
}

kontainer {
    singleton(AuditHookMarkers::class)
}
```

## Batch insert, profiling and CLI

`BatchInsertRepository` (Karango; Monko through `insertMany`): `batchInsertValues(values)`, `batchInsert(news)`,
`batchInsertPairs(key to value)`, one query, results in input order.

`VaultConfig(profile = true)` (funktor: `funktor.vault.profile`) records every query of a request, with timing and
values, in the request's `QueryProfiler`; `explain = true` adds the query plan. Off by default.
A credentials repository is built with `driver.withholdingQueryValues()` (Karango, Monko): timings and text, no values.

CLI commands (funktor: `--cli`): `vault:repositories:ensure`, `vault:indexes:ensure`, `vault:indexes:validate`,
`vault:indexes:re-create`.

## Soft delete

A `SoftDeletable` entity is deleted by setting its `softDelete` marker (`SoftDelete(deletedAt)`), not by removing the
row. A model convention only: Vault filters nothing. `findById` returns a soft-deleted entity, the row keeps its
unique indexes, and every query excludes deleted rows itself with `notDeleted(x.softDelete)` (Karango AQL and Monko
DSL alike).

## EntityCache

The `EntityCache` deduplicates entity lookups within a request scope. `Ref<T>` resolution goes through it, so a
referenced entity is loaded once per cache. `findById` does not read from it.

Reads and writes of a repository keep it current, on Karango and Monko alike:

- An insert or save puts what it stored: on Karango the document the server returns, on Monko the object written, as
  it is (not read back).
- A find puts every `Stored` it returns, unless, after its query was sent, that id was written, the cache cleared,
  or a newer read cached it (a `Ref` that found nothing included): a read that raced a remove or a save does not
  undo it. On Karango this holds for a cursor collected later, too, and for `cache()` on both backends.
- A remove marks the id as gone: a later `Ref` to it fails "not found". A bulk remove or `removeAll` clears the cache,
  also when it fails.
- A write the repository does not see leaves the cache as it was: a raw AQL `UPDATE` or `REMOVE`, the Monko driver's
  `deleteMany` or `updateMany`. A raw AQL `REMOVE` whose `OLD` documents come back as `Stored` (through `find`) even
  puts the removed documents.
- A legacy Monko document whose `_key` has a slash is never cached: a `Ref` does not find it (ULTRA-00111).

```kotlin
// Synchronous
cache.getOrPut(id) { loadEntity() }

// Suspend
cache.getOrPutAsync(id) { loadEntityAsync() }
```

The cache is created per request (dynamic lifecycle in Kontainer) and shared across all repositories.

---

### Converting Between Types {#vault-converting}

# Converting Between Types

```kotlin
val stored: Stored<Person> = repo.findById(id)!!

// Stored -> Ref (eager, value already loaded)
val ref: Ref<Person> = stored.asRef

// Any Storable -> Stored (a lazy Ref must be resolved first, otherwise this throws)
val backToStored: Stored<Person> = ref.asStored
```

---

### Identity Comparisons {#vault-identity}

# Identity Comparisons

```kotlin
val a: Stored<Person> = repo.findById("id1")!!
val b: Stored<Person> = repo.findById("id2")!!

a hasSameIdAs b    // false -- different IDs
a hasOtherIdThan b // true

val list = listOf(a, b)
a hasIdIn list     // true
```

---

### Type-Safe Casting {#vault-casting}

# Type-Safe Casting

```kotlin
sealed class Animal {
    data class Dog(val name: String) : Animal()
    data class Cat(val name: String) : Animal()
}

val stored: Stored<Animal> = repo.findById(id)!!

// Safe downcast -- returns null if the type doesn't match
val dog: Stored<Animal.Dog>? = stored.castTyped<Animal.Dog>()
val cat: Stored<Animal.Cat>? = stored.castTyped<Animal.Cat>()
```
