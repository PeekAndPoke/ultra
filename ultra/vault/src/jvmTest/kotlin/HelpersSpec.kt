package io.peekandpoke.ultra.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class HelpersSpec : StringSpec({

    "ensureKey extracts key from id with slash" {
        "collection/abc123".ensureKey shouldBe "abc123"
    }

    "ensureKey returns input when no slash" {
        "abc123".ensureKey shouldBe "abc123"
    }

    "ensureKey with empty collection" {
        "/key".ensureKey shouldBe "key"
    }

    // A document key never contains a slash (ArangoDB forbids it), so an id has at most one (ULTRA-00111)

    "ensureKey refuses an id with more than one slash" {
        shouldThrow<IllegalArgumentException> { "collection/a/b".ensureKey }
        shouldThrow<IllegalArgumentException> { "a/b/c/d".ensureKey }
        shouldThrow<IllegalArgumentException> { "//".ensureKey }
    }

    "ensureKey of an id without a key is empty" {
        "collection/".ensureKey shouldBe ""
    }

    // keyIn: the key an id names in one collection, or null  /////////////////////////////////////////////////////////

    "keyIn returns a bare key unchanged" {
        "abc123".keyIn("collection") shouldBe "abc123"
    }

    "keyIn returns the key of an id of that collection" {
        "collection/abc123".keyIn("collection") shouldBe "abc123"
    }

    "keyIn is null for an id of another collection" {
        "other/abc123".keyIn("collection").shouldBeNull()
        "collection2/abc123".keyIn("collection").shouldBeNull()
        "collectio/abc123".keyIn("collection").shouldBeNull()
        "/abc123".keyIn("collection").shouldBeNull()
    }

    "keyIn is null for an id with more than one slash, even of that collection" {
        "collection/abc123/x".keyIn("collection").shouldBeNull()
        "collection/x/abc123".keyIn("collection").shouldBeNull()
        "other/collection/abc123".keyIn("collection").shouldBeNull()
    }

    "keyIn of an id of that collection without a key is empty" {
        "collection/".keyIn("collection") shouldBe ""
    }

    // keyInForWrite: as keyIn, but an id with several slashes throws  ////////////////////////////////////////////////

    "keyInForWrite returns the key of a bare key and of an id of that collection" {
        "abc123".keyInForWrite("collection") shouldBe "abc123"
        "collection/abc123".keyInForWrite("collection") shouldBe "abc123"
    }

    "keyInForWrite is null for an id of another collection" {
        "other/abc123".keyInForWrite("collection").shouldBeNull()
    }

    "keyInForWrite refuses an id with more than one slash" {
        shouldThrow<IllegalArgumentException> { "collection/abc123/x".keyInForWrite("collection") }
    }

    // requireValidIds: a key has no slash, an id at most one  ////////////////////////////////////////////////////////

    "requireValidIds accepts a well-formed new and stored entity" {
        New(value = 1, _key = "abc123").requireValidIds()._key shouldBe "abc123"
        New(value = 1).requireValidIds()._key shouldBe ""
        Stored(value = 1, _id = "collection/abc123").requireValidIds()._key shouldBe "abc123"
    }

    "requireValidIds refuses a key with a slash" {
        shouldThrow<IllegalArgumentException> { New(value = 1, _key = "a/b").requireValidIds() }
        shouldThrow<IllegalArgumentException> {
            Stored(value = 1, _id = "collection/abc123", _key = "a/b").requireValidIds()
        }
    }

    "requireValidIds refuses an id with more than one slash" {
        shouldThrow<IllegalArgumentException> { New(value = 1, _id = "collection/a/b", _key = "b").requireValidIds() }
    }

    "Stored refuses an id with more than one slash when it derives the key from it" {
        shouldThrow<IllegalArgumentException> { Stored(value = 1, _id = "collection/a/b") }
    }

    "error messages carry no part of the id" {
        val error = shouldThrow<IllegalArgumentException> { "collection/secret/x".ensureKey }

        error.message.shouldNotContain("secret")
    }
})
