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

    // keyInForRemove: as keyIn, but an id with several slashes throws  ///////////////////////////////////////////////

    "keyInForRemove returns the key of a bare key and of an id of that collection" {
        "abc123".keyInForRemove("collection") shouldBe "abc123"
        "collection/abc123".keyInForRemove("collection") shouldBe "abc123"
    }

    "keyInForRemove is null for an id of another collection" {
        "other/abc123".keyInForRemove("collection").shouldBeNull()
    }

    "keyInForRemove refuses an id with more than one slash" {
        shouldThrow<IllegalArgumentException> { "collection/abc123/x".keyInForRemove("collection") }
    }

    // requireKeyIn: for writes and query builders, a foreign or malformed id throws  //////////////////////////////////

    "requireKeyIn returns the key of a bare key and of an id of that collection" {
        "abc123".requireKeyIn("collection") shouldBe "abc123"
        "collection/abc123".requireKeyIn("collection") shouldBe "abc123"
        "".requireKeyIn("collection") shouldBe ""
    }

    "requireKeyIn refuses an id of another collection" {
        shouldThrow<IllegalArgumentException> { "other/abc123".requireKeyIn("collection") }
        shouldThrow<IllegalArgumentException> { "/abc123".requireKeyIn("collection") }
    }

    "requireKeyIn refuses an id without a key" {
        shouldThrow<IllegalArgumentException> { "collection/".requireKeyIn("collection") }
    }

    "requireKeyIn refuses an id with more than one slash" {
        shouldThrow<IllegalArgumentException> { "collection/abc123/x".requireKeyIn("collection") }
    }

    // requireValidIds: a key has no slash, an id at most one and of this collection  /////////////////////////////////

    "requireValidIds accepts a well-formed new and stored entity" {
        New(value = 1, _key = "abc123").requireValidIds("collection")._key shouldBe "abc123"
        New(value = 1).requireValidIds("collection")._key shouldBe ""
        Stored(value = 1, _id = "collection/abc123").requireValidIds("collection")._key shouldBe "abc123"
    }

    "requireValidIds accepts a stored entity whose _key has a slash when its _id is exactly <collection>/<_key>" {
        // Legacy Monko documents, written before keys were checked
        Stored(value = 1, _id = "collection/a/b", _key = "a/b").requireValidIds("collection")._key shouldBe "a/b"
    }

    "requireValidIds refuses a stored entity whose _id is not exactly <collection>/<_key>" {
        shouldThrow<IllegalArgumentException> {
            Stored(value = 1, _id = "collection/abc123", _key = "a/b").requireValidIds("collection")
        }
        shouldThrow<IllegalArgumentException> {
            Stored(value = 1, _id = "collection/a", _key = "b").requireValidIds("collection")
        }
        shouldThrow<IllegalArgumentException> { Stored(value = 1, _id = "abc123").requireValidIds("collection") }
        shouldThrow<IllegalArgumentException> { Stored(value = 1, _id = "collection/", _key = "").requireValidIds("other") }
    }

    "requireValidIds refuses a new entity whose key has a slash" {
        shouldThrow<IllegalArgumentException> { New(value = 1, _key = "a/b").requireValidIds("collection") }
    }

    "requireValidIds refuses an id with more than one slash" {
        shouldThrow<IllegalArgumentException> {
            New(value = 1, _id = "collection/a/b", _key = "b").requireValidIds("collection")
        }
    }

    "requireValidIds refuses an id of another collection" {
        shouldThrow<IllegalArgumentException> { Stored(value = 1, _id = "other/abc123").requireValidIds("collection") }
        shouldThrow<IllegalArgumentException> {
            New(value = 1, _id = "other/abc123", _key = "abc123").requireValidIds("collection")
        }
    }

    "keyPartOrNull is the key part, or null for more than one slash" {
        "collection/abc123".keyPartOrNull() shouldBe "abc123"
        "abc123".keyPartOrNull() shouldBe "abc123"
        "collection/a/b".keyPartOrNull().shouldBeNull()
    }

    "Stored refuses an id with more than one slash when it derives the key from it" {
        shouldThrow<IllegalArgumentException> { Stored(value = 1, _id = "collection/a/b") }
    }

    "error messages carry no part of the id" {
        shouldThrow<IllegalArgumentException> { "collection/secret/x".ensureKey }.message.shouldNotContain("secret")
        shouldThrow<IllegalArgumentException> { "other/secret".requireKeyIn("collection") }.message
            .shouldNotContain("secret")
    }
})
