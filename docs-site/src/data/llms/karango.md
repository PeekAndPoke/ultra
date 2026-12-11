## Karango — Type-Safe ArangoDB

### Overview {#karango-overview}

# Karango — Type-Safe ArangoDB in Kotlin

Write AQL queries in Kotlin with full type safety. Your IDE catches query errors before ArangoDB does.

## The Problem

ArangoDB's query language (AQL) is powerful, but building queries as strings is error-prone. Typos in field names, wrong
collection references, mismatched types — you only find out at runtime. And refactoring? Good luck finding all the
queries that reference a renamed field.

## The Solution

```kotlin
@Vault
data class Person(val name: String, val age: Int)

class PersonsRepo(driver: KarangoDriver) : EntityRepository<Person>(
    name = "persons", storedType = kType(), driver = driver
)

// Type-safe query — field names are checked at compile time
val adults = repo.findList {
    FOR(repo) { person ->
        FILTER(person.name EQ "Alice")   // person.name is type-safe
        FILTER(person.age GTE 18)        // person.age is type-safe
        SORT(person.age.DESC)
        LIMIT(10)
        RETURN(person)
    }
}
```

Rename `name` to `fullName` in the data class? The compiler tells you every query that needs updating. Misspell a field?
Red squiggle before you even run the code.

## How It Works

1. Annotate your data class with `@Vault`
2. KSP generates type-safe property accessors at compile time
3. Write queries using a Kotlin DSL that mirrors AQL syntax
4. Karango compiles the DSL to AQL strings and executes them against ArangoDB

## What You Get

- **Type-Safe Queries** — Field names, types, and operators checked at compile time via KSP-generated accessors.
- **Repository Pattern** — Full CRUD: insert, save, remove, find, batch insert. With lifecycle hooks and index
  management.
- **100+ AQL Functions** — Math, string, array, type-check, and aggregate functions — all available in the Kotlin DSL.
- **Async & Coroutines** — All operations are `suspend` functions. Cursors expose results as a Flow; the first
  collection fetches and buffers every batch.
- **Slumber Integration:** serialization via Slumber: polymorphic types, entity references, and strict reading. A
  stored value that cannot be read fails with its path.
- **Used Across Funktor** — Funktor's authentication, logging, cluster and messaging modules can store their data
  with it (`useKarango()`).

---

### Getting Started {#karango-getting-started}

# Getting Started

Connect to ArangoDB, define an entity, and run your first type-safe query.

## 1. Add dependencies

```kotlin
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp") // For type-safe property generation
}

dependencies {
    implementation("io.peekandpoke.karango:core:{{ultraVersion}}")
    ksp("io.peekandpoke.karango:ksp:{{ultraVersion}}")
}
```

## 2. Define your entity

Annotate data classes with `@Vault`. KSP generates type-safe property accessors at compile time.

```kotlin
import io.peekandpoke.ultra.vault.Vault

@Vault
data class Person(
    val name: String,
    val age: Int,
    val email: String? = null,
)
```

## 3. Create a repository

```kotlin
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType

class PersonsRepo(driver: KarangoDriver) : EntityRepository<Person>(
    name = "persons",          // ArangoDB collection name
    storedType = kType(),      // Type reference for serialization
    driver = driver,
)
```

## 4. Configure the connection

```kotlin
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.ultra.common.model.Redacted

val config = ArangoDbConfig(
    host = "localhost",
    port = 8529,
    user = "root",
    password = Redacted(""),
    database = "my_app",
)
```

With Kontainer (dependency injection). Karango builds on the Vault and logging modules, and Vault's timestamp hooks
need a `Kronos`; a Funktor app registers all three through `funktor(...)`:

```kotlin
import io.peekandpoke.karango.karango
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.ultraLogging
import io.peekandpoke.ultra.vault.VaultConfig
import io.peekandpoke.ultra.vault.ultraVault

val blueprint = kontainer {
    instance(Kronos::class, Kronos.systemUtc)
    ultraLogging()
    ultraVault(VaultConfig.default)

    karango(config)

    // Register your repositories
    singleton(PersonsRepo::class)
}
```

## 5. Basic CRUD

```kotlin
// Insert
val stored = repo.insert(Person("Alice", 30, "alice@example.com"))
// stored._id = "persons/abc123"
// stored._key = "abc123"
// stored() -> Person(name="Alice", age=30, ...)

// Find by ID
val found = repo.findById(stored._id)

// Update
repo.save(found!!.modify { it.copy(age = 31) })

// Delete
repo.remove(found)

// Find all
val everyone = repo.findAll().toList()
```

## 6. Your first query

```kotlin
// Type-safe query with the Karango DSL
val results = repo.findList {
    FOR(repo) { person ->
        FILTER(person.age GTE 18)
        SORT(person.name.ASC)
        RETURN(person)
    }
}

// results: List<Stored<Person>>
```

The `person.age` and `person.name` accessors are generated by KSP — they're compile-time checked. If you rename a field
in the data class, the compiler catches every query that references it.

---

### Entity Model {#karango-entity-model}

# Entity Model

Any Kotlin data class can become a database entity. Karango wraps it with metadata (IDs, revisions) using the
`Storable<T>` hierarchy — your data stays clean, the database details live in the wrapper.

## The core idea

Your data class is just data. ArangoDB metadata (`_id`, `_key`, `_rev`) lives in the wrapper, not in your class:

```kotlin
// Your data — no database concerns
@Vault
data class Person(val name: String, val age: Int)

// After inserting into ArangoDB:
val stored: Stored<Person> = repo.insert(Person("Alice", 30))

stored()      // Person(name="Alice", age=30) — your data
stored._id    // "persons/abc123" — database ID
stored._key   // "abc123" — document key
stored._rev   // "_abc123def" — document revision
```

## The Storable hierarchy

Karango uses the `Storable<T>` sealed hierarchy from the shared Vault module. Three concrete types -- `New<T>`,
`Stored<T>`, and `Ref<T>` -- represent different entity lifecycle states. Here is a quick example of the most common
pattern:

```kotlin
// Load -> modify -> save
val person: Stored<Person> = repo.findById(id)!!

person().name  // "Alice" -- access your data
person._id         // "persons/abc123" -- database metadata

val updated = person.modify { it.copy(name = "Alice Smith") }
repo.save(updated)  // updated._id is still "persons/abc123"
```

For the complete Storable hierarchy reference -- including `New`, `Stored`, `Ref`, type conversions, identity
comparisons, and type-safe casting -- see the [Vault documentation](https://peekandpoke.io/llms/vault.md).

---

### Query DSL {#karango-query-dsl}

# Query DSL

A Kotlin DSL that mirrors AQL syntax. Reads like a query, compiles like code.

## FOR loops

Every query starts with `FOR` — iterate over a collection:

```kotlin
repo.findList {
    FOR(repo) { person ->
        // person is a type-safe expression — its properties are compile-time checked
        RETURN(person)
    }
}
```

## Filtering

Use comparison operators directly on typed fields:

```kotlin
FOR(repo) { person ->
    FILTER(person.name EQ "Alice")          // equals
    FILTER(person.age NE 0)                 // not equals
    FILTER(person.age GT 18)                // greater than
    FILTER(person.age GTE 18)               // greater than or equal
    FILTER(person.age LT 65)               // less than
    FILTER(person.age LTE 65)              // less than or equal
    RETURN(person)
}
```

### String matching

```kotlin
FILTER(person.name LIKE "Ali%")            // SQL-like pattern
FILTER(person.email REGEX "^[a-z]+@")     // regex match
```

### Collection operators

```kotlin
FILTER(person.age IN listOf(25, 30, 35))
FILTER(person.name NOT_IN listOf("test", "admin"))
```

### Logical operators

```kotlin
FILTER((person.age GTE 18) AND (person.age LTE 65))
FILTER((person.name EQ "Alice") OR (person.name EQ "Bob"))
```

## Sorting

```kotlin
FOR(repo) { person ->
    SORT(person.name.ASC)                  // ascending
    SORT(person.age.DESC)                  // descending
    SORT(person.name.ASC, person.age.DESC) // multi-field sort
    RETURN(person)
}
```

## Pagination

```kotlin
FOR(repo) { person ->
    LIMIT(10)                 // first 10
    LIMIT(20, 10)             // skip 20, take 10
    SKIP(5)                   // skip first 5
    PAGE(page = 2, epp = 20) // page 2, 20 entries per page
    RETURN(person)
}
```

## Nested property access

KSP generates accessors for nested types. Access nested fields with dots:

```kotlin
@Vault
data class Address(val city: String, val zip: String)

@Vault
data class Person(
    val name: String,
    val address: Address,
    val tags: List<String> = emptyList(),
)

FOR(repo) { person ->
    // Nested field access — compile-time checked
    FILTER(person.address.city EQ "Berlin")
    FILTER(person.address.zip EQ "10115")

    // Array expansion with an array comparison operator
    FILTER(person.tags.expand() ANY EQ("vip"))
    // Generates: person.tags[*] ANY == "vip"

    RETURN(person)
}
```

## LET variables

Bind values or sub-queries to variables:

```kotlin
repo.findList {
    val searchTerm = LET("search", "alice")

    FOR(repo) { person ->
        FILTER(CONTAINS(LOWER(person.name), searchTerm))
        RETURN(person)
    }
}
```

## INSERT, UPDATE, REMOVE

### Insert

```kotlin
repo.findList {
    val docs = LET(
        "docs", listOf(
            Person("Alice", 30),
            Person("Bob", 25),
        )
    )

    FOR(docs) { doc ->
        INSERT(doc) INTO repo
    }
}
```

### Update fields

```kotlin
repo.findList {
    FOR(repo) { person ->
        FILTER(person.name EQ "Alice")
        UPDATE(person, repo) {
            put({ name }) { CONCAT(name, " Updated".aql) }
        }
        RETURN_NEW(person)
    }
}
```

### Remove

```kotlin
repo.find {
    FOR(repo) { person ->
        FILTER(person.age LT 18)
        REMOVE(person._key).IN(repo)
    }
}
```

## Return variants

```kotlin
RETURN(person)              // return the document
RETURN_NEW(person)          // return the document after UPDATE/INSERT
RETURN_OLD(person)          // return the document before UPDATE/REMOVE
RETURN_DISTINCT(person)     // return unique results
RETURN_COUNT()              // return the count instead of documents
```

## AQL functions

Karango wraps 100+ AQL functions. A few examples:

```kotlin
// String functions
FILTER(CONTAINS(LOWER(person.name), "alice".aql))
FILTER(LENGTH(person.name) GT 3)

// Math functions
val total = LET("total", SUM(prices))

// Array functions
val unique = LET("unique", UNIQUE(person.tags))

// Type checking
FILTER(IS_NOT_NULL(person.email))

// Document lookup
val doc = DOCUMENT(repo, "persons/abc123")
```

---

### Repositories {#karango-repositories}

# Repositories

EntityRepository gives you CRUD, batch operations, custom queries, and cursor streaming — all as `suspend` functions.

## Defining a repository

```kotlin
@Vault
data class BlogPost(
    val title: String,
    val content: String,
    val author: String,
    val published: Boolean = false,
)

class BlogPostsRepo(driver: KarangoDriver) : EntityRepository<BlogPost>(
    name = "blog_posts",
    storedType = kType(),
    driver = driver,
)
```

That's it. You get full CRUD, queries, batch operations, and index management for free.

## Insert

```kotlin
val post = BlogPost("Hello World", "My first post", "Alice")

// Insert and get the stored version (with _id, _key, _rev)
val stored: Stored<BlogPost> = repo.insert(post)

println(stored._id)         // "blog_posts/abc123"
println(stored._key)        // "abc123"
println(stored().title) // "Hello World"

// Insert with explicit key
val stored2 = repo.insert("my-key", post)
```

## Find

```kotlin
// By ID
val post: Stored<BlogPost>? = repo.findById("blog_posts/abc123")

// By multiple IDs
val posts: Cursor<Stored<BlogPost>> = repo.findByIds("id1", "id2", "id3")

// All documents
val all: Cursor<Stored<BlogPost>> = repo.findAll()

// Custom query — returns a cursor
val published = repo.find {
    FOR(repo) { post ->
        FILTER(post.published EQ true)
        SORT(post.title.ASC)
        RETURN(post)
    }
}

// Convenience: returns a List directly
val list = repo.findList {
    FOR(repo) { post ->
        FILTER(post.author EQ "Alice")
        RETURN(post)
    }
}

// Convenience: returns the first match
val first = repo.findFirst {
    FOR(repo) { post ->
        FILTER(post.title EQ "Hello World")
        LIMIT(1)
        RETURN(post)
    }
}
```

## Update

```kotlin
// Save a modified entity
val updated = repo.save(stored.modify { it.copy(published = true) })

// Modify by ID: loads, modifies and saves (not atomic, no revision check)
repo.modifyById(stored._id) { post ->
    post.copy(published = true)
}

// Conditional modify — only if the condition holds
// condition receives Stored<T>, modify receives T
repo.modifyByIdWhen(
    stored._id,
    condition = { !it.value.published },
    modify = { it.copy(published = true) },
)
```

## Remove

```kotlin
// By stored entity
repo.remove(stored)

// By ID or key
repo.remove("blog_posts/abc123")

// Remove all documents
repo.removeAll()
```

`remove(stored)` and `remove(idOrKey)` return count 0 when the document is already gone (Arango error 1202). Any other
Arango error is thrown as `KarangoQueryException`, including 1200 when another transaction holds the document: the
delete did not happen and may be retried. An empty key (e.g. from `"collection/"`) gives count 0, as on Monko; a key
with illegal characters is not found (1202). `remove(idOrKey)` with an id of another collection gives count 0 too, one
with more than one slash throws `IllegalArgumentException`, and `findById` and `findByIds` find nothing for either.
`remove(entity)` refuses an entity whose `_id` is not exactly `"<repository name>/<_key>"` with
`IllegalArgumentException`. `remove(entities)` skips a document it cannot remove.

## Batch insert

```kotlin
val posts = listOf(
    BlogPost("Post 1", "Content 1", "Alice"),
    BlogPost("Post 2", "Content 2", "Bob"),
    BlogPost("Post 3", "Content 3", "Alice"),
)

val stored: List<Stored<BlogPost>> = repo.batchInsertValues(posts)
```

Batch insert runs hooks on each entity, just like single inserts.

## Cursors

Queries return `Cursor<T>`, a Flow-based wrapper. Use `asFlow()` for a Flow or the suspend convenience extensions for
common operations. The first collection fetches and buffers the whole result, so a cursor can be iterated more than
once:

```kotlin
val cursor = repo.findAll()

cursor.count      // number of results the query returned
cursor.fullCount  // matches ignoring LIMIT; needs the fullCount query option (findAll sets it)

// Collect all results
cursor.toList()                                           // suspend

// Iterate
cursor.forEach { stored -> println(stored().title) }  // suspend

// Transform and filter (all suspend)
cursor.map { it().title }
cursor.filter { it().published }
cursor.firstOrNull()
cursor.groupBy { it().author }

// Flow-based streaming
cursor.asFlow().collect { ... }  // Flow needs kotlinx-coroutines-core on your classpath
```

Results are deserialized on the first collection. `Stored<T>` entities are automatically cached in the `EntityCache` for deduplication.
All cursor convenience methods (`map`, `filter`, `forEach`, `toList`, etc.) are `suspend` functions.

## The Stored<T> wrapper

Every entity loaded from ArangoDB is wrapped in `Stored<T>`:

```kotlin
val stored: Stored<BlogPost> = repo.findById(id)!!

stored._id     // ArangoDB document ID: "blog_posts/abc123"
stored._key    // Document key: "abc123"
stored._rev    // Revision: "_abc123"
stored()       // The actual BlogPost data class

// Create a modified version
val modified = stored.modify { it.copy(title = "New Title") }

// Save it back
repo.save(modified)
```

## Query errors

A failed query throws `KarangoQueryException`, also when a later batch of a streaming cursor fails. It carries the
`query` and Arango's `errorNum` and `responseCode` (null when the server did not answer): test those, e.g.
`e.errorNum == 1210` for a unique constraint violation. Its message holds the AQL with the bind parameter names, but
not the server's error text, and it chains no cause: that text quotes values, such as the conflicting `_key`. Raw AQL
from `AqlTypedQuery.of` may hold literals and is left out of the message.

## Accessing the repository from Database

Use extension properties to access repositories through the Database:

```kotlin
// Define an accessor
val Database.blogPosts get() = getRepository<BlogPostsRepo>()

// Use it
database.blogPosts.findAll()
database.blogPosts.insert(New(post))
```

---

### Indexes & Hooks {#karango-indexes-and-hooks}

# Indexes & Hooks

Define indexes with a type-safe DSL and hook into entity lifecycle events.

## Persistent indexes

Override `buildIndexes()` in your repository to define indexes. Field paths are type-safe — the same KSP-generated
accessors used in queries:

```kotlin
class PersonsRepo(driver: KarangoDriver) : EntityRepository<Person>(
    name = "persons", storedType = kType(), driver = driver
) {
    override fun KarangoIndexBuilder<Person>.buildIndexes() {
        // Single-field index
        persistentIndex {
            field { name }
        }

        // Compound index
        persistentIndex {
            field { age }
            field { name }
        }

        // Named index with options
        persistentIndex {
            name("idx_email_unique")
            field { email }
            options { unique(true) }
        }
    }
}
```

Indexes are automatically created when the repository is ensured. If an index with the same name exists with other
fields, Karango drops and recreates it. With the same fields but another type or other options (`unique`, `sparse`, TTL
`expireAfter`, ...) it is kept and a warning names the differences; `validateIndexes()` reports it and
`recreateIndexes()` rebuilds it. So is a TTL index (one per collection) with other fields, and an index of a type Karango
cannot put back (geo, inverted, ...) is never dropped. An option left unset means the ArangoDB default.

## TTL indexes

For documents that should expire automatically:

```kotlin
@Vault
data class Session(
    val userId: String,
    val token: String,
    val expiresAt: Long,  // epoch seconds
)

class SessionsRepo(driver: KarangoDriver) : EntityRepository<Session>(
    name = "sessions", storedType = kType(), driver = driver
) {
    override fun KarangoIndexBuilder<Session>.buildIndexes() {
        ttlIndex {
            field { expiresAt }
            options { expireAfter(0) }  // expire at the stored timestamp (also the default)
        }
    }
}
```

## Nested field indexes

```kotlin
@Vault
data class Address(val city: String, val zip: String)

@Vault
data class Person(val name: String, val address: Address)

override fun KarangoIndexBuilder<Person>.buildIndexes() {
    persistentIndex {
        field { address.city }
        field { address.zip }
    }
}
```

## Lifecycle hooks

Hooks run on insert, save, and remove operations. The most common use case: automatic timestamps.

### Timestamped entities

```kotlin
@Vault
data class Article(
    val title: String,
    val content: String,
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

class ArticlesRepo(
    driver: KarangoDriver,
    timestamped: TimestampedHook,
) : EntityRepository<Article>(
    name = "articles",
    storedType = kType(),
    driver = driver,
    hooks = Hooks.of<Article>(timestamped.onBeforeSave()),
)
```

Now `createdAt` is set on first insert and `updatedAt` is updated on every save — automatically.

### Custom hooks

```kotlin
class AuditHook : Hooks.OnAfterSave<Article> {
    override suspend fun <X : Article> onAfterSave(
        repo: Repository<Article>,
        stored: Stored<X>,
    ) {
        println("Article saved: ${stored._id}")
    }
}

class DeleteHook : Hooks.OnAfterDelete<Article> {
    override suspend fun <X : Article> onAfterDelete(
        repo: Repository<Article>,
        deleted: Stored<X>,
    ) {
        println("Article deleted: ${deleted._id}")
    }
}

// Register hooks
hooks = Hooks.of<Article>()
    .plus(AuditHook())
    .plus(DeleteHook())
```

### OnBeforeSave — transforming data

```kotlin
class NormalizeHook : Hooks.OnBeforeSave<Article> {
    override fun <X : Article> onBeforeSave(
        repo: Repository<Article>,
        storable: Storable<Article>,
    ): Storable<X> {
        @Suppress("UNCHECKED_CAST")
        return storable.modify { article ->
            article.copy(title = article.title.trim())
        } as Storable<X>
    }
}
```

`OnBeforeSave` can modify the entity before it's persisted — use it for normalization, validation, or computed fields.

## Hook execution order

- **insert()**: OnBeforeSave -> persist -> OnAfterSave
- **save()**: OnBeforeSave -> persist -> OnAfterSave
- **remove(stored)**: delete -> OnAfterDelete, only when something was deleted (removing an entity that is already
  gone runs none; removing by id or key, a list of entities, or `removeAll()` runs no hooks)
- **batchInsert()**: OnBeforeSave (each) -> persist all -> OnAfterSave (each)

---

### Kontainer Integration {#karango-kontainer-integration}

# Kontainer Integration

Karango plugs into Kontainer for automatic repository discovery, dependency injection, and per-request database scoping.

## Setting up Karango with Kontainer

One line registers the Karango infrastructure. It builds on the Vault and logging modules, and Vault's timestamp
hooks need a `Kronos`; a Funktor app registers these through `funktor(...)`:

```kotlin
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.ultraLogging
import io.peekandpoke.ultra.vault.VaultConfig
import io.peekandpoke.ultra.vault.ultraVault

val blueprint = kontainer {
    instance(Kronos::class, Kronos.systemUtc)
    ultraLogging()
    ultraVault(VaultConfig.default)   // Database, EntityCache, profiler, hook scope

    // Register Karango module — sets up driver, codec, and DB connection
    karango(
        ArangoDbConfig(
            host = "localhost",
            port = 8529,
            database = "my_app",
        )
    )

    // Register your repositories as singletons
    singleton(PersonsRepo::class)
    singleton(BlogPostsRepo::class)
    singleton(CommentsRepo::class)
}
```

The `karango(config)` call registers:

- `ArangoDatabaseAsync` — the raw ArangoDB connection (cached per config)
- `KarangoDriver` — query executor (dynamic, created per request)
- `KarangoCodec` — serialization with Vault + Slumber integration (dynamic)

## How the Database discovers repositories

The `Database` class receives all registered `Repository<*>` instances via a `Lookup<Repository<*>>`. Kontainer
automatically collects all services that implement `Repository<*>` and injects them:

```kotlin
// Kontainer automatically discovers all Repository<*> implementations
// and passes them to the Database class as a Lookup<Repository<*>>

// You DON'T register the Database yourself: ultraVault() does, and it picks up every repository.
// Just register your repositories:

val blueprint = kontainer {
    // ... Kronos, ultraLogging() and ultraVault() as above
    karango(config)

    singleton(PersonsRepo::class)
    singleton(ArticlesRepo::class)
}

// When creating a kontainer instance:
val kontainer = blueprint.create()

// The Database now knows about PersonsRepo and ArticlesRepo
val database: Database = kontainer.get(Database::class)

database.getRepositories()
// -> [PersonsRepo, ArticlesRepo]
```

## Accessing repositories through Database

Define extension properties for convenient typed access:

```kotlin
// Define accessors (typically next to your repository class)
val Database.persons get() = getRepository<PersonsRepo>()
val Database.articles get() = getRepository<ArticlesRepo>()
val Database.comments get() = getRepository<CommentsRepo>()

// Use them anywhere you have a Database
suspend fun getActiveUsers(database: Database): List<Stored<Person>> {
    return database.persons.findList {
        FOR(database.persons) { person ->
            FILTER(person.age GTE 18)
            RETURN(person)
        }
    }
}
```

## Repository by type lookup

The Database can also find which repository stores a given entity type:

```kotlin
// Find the repository that stores Person entities
val repo = database.getRepositoryStoring(Person::class)
// -> PersonsRepo

// Check if any repository handles a type
database.hasRepositoryStoring(Person::class)  // true
database.hasRepositoryStoring(Unknown::class)  // false

// Find by repository name (the collection name)
val byName = database.getRepository("persons")
// -> PersonsRepo
```

## Database lifecycle

On startup, ensure all collections and indexes exist:

```kotlin
val database: Database = kontainer.get(Database::class)

// Create missing collections, then ensure the indexes of each
database.ensureRepositories()

// Ensure the indexes defined in buildIndexes() and report the result
val report: List<VaultModels.IndexesInfo> = database.ensureIndexes()

// Or only report, without changing anything
database.validateIndexes()
```

`ensureIndexes()` creates missing indexes. An index with the same name but other fields is dropped and re-created, so
it is briefly missing. If the server refuses the new one (a unique index over duplicate values, say), the old one is
put back and an error is logged, and that is tried again at every start until the data is fixed, the old index briefly
missing each time; if putting it back fails too, the collection has neither. An index with the same name and fields
but another type or other options is kept, with a warning; `validateIndexes()` reports it as missing and excess.
`recreateIndexes()` drops EVERY index of the repository and creates the definitions: one the server refuses is then
missing (an error is logged, nothing is put back). For a single index, drop it by hand and let `ensureIndexes()`
create it. Before tightening an index, check the data for duplicates; `validateIndexes()` afterwards shows what is
missing. Indexes that are not defined are kept by `ensureIndexes()`; they show in `excessIndexes`, and only
`recreateIndexes()` removes them. `database.recreateIndexes()` returns the same report as `ensureIndexes()`.

`ensureRepositories()`, `ensureIndexes()` and `recreateIndexes()` go through every repository even when one fails,
then throw a `VaultException` that names those that failed, with their errors attached. At app start (`EnsureRepositoriesOnAppStarting`) each failure is logged as it happens, and then the app does not start.
An index the server refuses is logged inside its repository and does not stop the start.

## Real-world example: Funktor app setup

Simplified from the Funktor demo app:

```kotlin
// FunktorDemoConfig implements AppConfig and adds arangodb: ArangoDbConfig
fun createBlueprint(config: FunktorDemoConfig) = kontainer {
    // Mount Funktor modules — each can opt into Karango storage
    funktor(
        config = config,
        logging = { useKarango() },    // Logs stored in ArangoDB
        cluster = { useKarango() },    // Job queues, locks in ArangoDB
        auth = { useKarango() },       // Auth records in ArangoDB
    )

    // Mount the ArangoDB connection
    karango(config.arangodb)

    // Application-specific repositories
    singleton(AdminUsersRepo::class)
}

// No startup code needed: the cluster module calls Database.ensureRepositories()
// when the app starts (EnsureRepositoriesOnAppStarting)
```

Each Funktor module (`logging`, `cluster`, `auth`) registers its own repositories when `useKarango()` is called. The
Database automatically discovers all of them.

## Dynamic vs singleton repositories

Repositories are typically registered as **singletons** — they hold no per-request state. As a repository injects the
dynamic `KarangoDriver`, the kontainer makes it semi-dynamic: one instance per kontainer. The `KarangoDriver` and
`KarangoCodec` are registered as **dynamic** (created per kontainer instance) because they carry per-request context
like the `EntityCache`:

```kotlin
// This is what karango(config) registers internally:
val KarangoModule = module { config: ArangoDbConfig ->
    // Shared connection — created once
    instance(ArangoDatabaseAsync::class, config.toArangoDb())

    // Per-request driver and codec
    dynamic(KarangoDriver::class)

    val codecConfig = getKarangoDefaultSlumberConfig()   // built once, reused
    dynamic(KarangoCodec::class) { database: Database, cache: EntityCache ->
        KarangoCodec(config = codecConfig, database = database, entityCache = cache)
    }
}
```

---

### Advanced Queries {#karango-advanced-queries}

# Advanced Queries

Aggregation, sub-queries, atomic updates, and patterns from production code.

## COLLECT (aggregation)

```kotlin
// Count documents
repo.queryList {
    FOR(repo) { person ->
        val total = COLLECT_WITH(COUNT, "total")
        RETURN(total)
    }
}

// Group by a field
repo.queryList {
    FOR(repo) { person ->
        val city = COLLECT("city", person.address.city)
        RETURN(city.assignee)
    }
}
```

## Sub-queries with LET

Use `LET` to bind sub-query results to variables:

```kotlin
repo.find {
    // First query: find IDs to delete
    val toDelete = LET(
        "toDelete",
        FOR(repo) { entry ->
            FILTER(entry.status EQ "completed")
            SORT(entry.createdAt.DESC)
            SKIP(100)  // keep the latest 100
            RETURN(entry)
        }
    )

    // Second query: delete them
    FOR(toDelete) { entry ->
        REMOVE(entry._key).IN(repo) { ignoreErrors = true }
    }
}
```

## Atomic claim pattern

UPDATE + RETURN_NEW in a single query — perfect for job queues:

```kotlin
@Vault
data class Job(
    val type: String,
    val state: State,
    val dueAt: MpInstant,
) {
    enum class State { WAITING, PROCESSING, DONE }
}

// Atomically claim the next due job
val claimed = repo.findFirst {
    FOR(repo) { job ->
        FILTER(job.dueAt.ts LTE now.toEpochMillis())
        FILTER(job.state EQ Job.State.WAITING)
        SORT(job.dueAt.ts.ASC)
        LIMIT(1)
        UPDATE(job, repo) {
            put({ state }) { Job.State.PROCESSING.aql }
        }
        RETURN_NEW(job)
    }
}
```

This is a real pattern from the Funktor cluster module — it atomically finds and claims background jobs.

## Full-text search pattern

Dynamic search across multiple fields:

```kotlin
suspend fun search(query: String, page: Int, epp: Int): Cursor<Stored<LogEntry>> {
    return repo.find {
        FOR(repo) { entry ->
            if (query.isNotBlank()) {
                val parts = query.trim().lowercase().split(" ").filter { it.isNotBlank() }
                FILTER(
                    parts.map { part ->
                        listOf(
                            CONTAINS(LOWER(entry.message), part.aql),
                            CONTAINS(LOWER(entry.loggerName), part.aql),
                        ).anyOrTrueIfEmpty
                    }.anyOrTrueIfEmpty
                )
            }

            SORT(entry.createdAt.DESC)
            PAGE(page = page, epp = epp)
            RETURN(entry)
        }
    }
}
```

This is adapted from the Funktor logging module, which also searches the stack trace. It splits the search query into
words and keeps an entry when any word is in its message or logger name.

## UPSERT

```kotlin
// Insert or replace the entire document
repo.find {
    UPSERT_REPLACE(person) INTO repo
}
```

## Arithmetic in queries

```kotlin
repo.queryList {
    val a = LET("a", 10)
    val b = LET("b", 20)

    RETURN((a + b) / 2.aql)  // (10 + 20) / 2
}
```

Operators `+`, `-`, `*`, `/`, `%` work on AQL expressions and produce AQL arithmetic.

## Document lookups

```kotlin
// Fetch a specific document by ID
val doc = DOCUMENT(repo, "persons/abc123")

// Fetch multiple documents
val docs = DOCUMENT(repo, listOf("id1", "id2", "id3"))
```

`DOCUMENT(repo, id)` and `DOCUMENT(repo, ids)` take keys or ids of that repository. An id of another collection, or
with more than one slash, throws `IllegalArgumentException` when the query is built; so does `REMOVE(entity) IN repo`,
`INSERT(entity) INTO repo` and `UPSERT_*(entity) INTO repo` for an entity whose `_id` names another collection.

## Type checking and casting

```kotlin
FOR(repo) { person ->
    FILTER(IS_NOT_NULL(person.email))
    FILTER(IS_STRING(person.name))

    // Type casting
    val ageStr = TO_STRING(person.age)
    val count = TO_NUMBER(LENGTH(person.tags))
    RETURN(person)
}
```

## Array operations in queries

```kotlin
@Vault
data class Team(val name: String, val members: List<String>)

FOR(repo) { team ->
    // Check if any member matches
    FILTER(team.members ANY EQ("Alice"))

    // Check all members
    FILTER(team.members ALL NE(""))

    // Array functions
    val count = LENGTH(team.members)
    val sorted = SORTED(team.members)
    val unique = UNIQUE(team.members)

    RETURN(team)
}
```

## Real-world example: complete repository

Simplified from the Funktor auth records repository, combining CRUD, custom queries, indexes, hooks, and TTL:

```kotlin
@Vault
data class AuthRecord(
    val realm: String,
    val ownerId: String,
    val type: String,
    val data: Map<String, Any?> = emptyMap(),
    val expiresAt: Long? = null,
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

class AuthRecordsRepo(
    driver: KarangoDriver,
    timestamped: TimestampedHook,
) : EntityRepository<AuthRecord>(
    name = "auth_records",
    storedType = kType(),
    driver = driver,
    hooks = Hooks.of<AuthRecord>(timestamped.onBeforeSave()),
) {
    override fun KarangoIndexBuilder<AuthRecord>.buildIndexes() {
        persistentIndex {
            field { realm }
            field { ownerId }
            field { type }
        }
        ttlIndex {
            field { expiresAt }
        }
    }

    suspend fun findLatest(
        realm: String,
        type: String,
        owner: String,
    ): Stored<AuthRecord>? = findFirst {
        FOR(repo) { r ->
            FILTER(r.type EQ type)
            FILTER(r.realm EQ realm)
            FILTER(r.ownerId EQ owner)
            SORT(r.createdAt.ts.DESC)
            LIMIT(1)
            RETURN(r)
        }
    }
}
```
