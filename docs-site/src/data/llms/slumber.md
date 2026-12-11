## Slumber — Serialization

### Overview {#slumber-overview}

# Slumber — Serialization for Kotlin

A serialization framework built for Kotlin's type system. Nullable types, default values, sealed classes — Slumber
handles them all without annotations or configuration.

## The Problem

You have a Kotlin data class. You want to serialize it to a Map (for a database, an API, a cache). Jackson needs
its Kotlin module. Gson ignores nullability. kotlinx.serialization needs a compiler plugin.

And when deserialization fails, you get a cryptic exception with no idea which nested field caused it.

## The Solution

```kotlin
data class User(val name: String, val age: Int, val email: String? = null)

val codec = Codec.default

// Serialize ("slumber")
val map = codec.slumber(User("Alice", 30))
// -> { "name": "Alice", "age": 30, "email": null }

// Deserialize ("awake")
val user = codec.awake<User>(mapOf("name" to "Bob", "age" to 25))
// -> User(name="Bob", age=25, email=null)
```

That's it. No annotations needed. No compiler plugin. Slumber uses Kotlin reflection to understand your data classes —
nullable fields, default values, generics, and all.

## What Makes It Different

- **Kotlin-First** — Understands `String` vs `String?`, default parameters, data classes, sealed classes — at the type
  level.
- **Strict Reading:** a present value that cannot be read is an error, under a nullable type or a default too. Only a
  null or a missing key gives null or the default.
- **One-Line Errors:** `Cannot read root.items[3].price: expected Double, got String`, with `path`, `expectedType` and
  `reason` on the exception. The input is never quoted.
- **Format-Agnostic** — Works with Maps and Lists, not JSON strings. Use it for databases, REST APIs, caches, or any
  storage backend.
- **Pluggable Modules** — Custom type handling via `SlumberModule`. No annotation processors — just implement an
  interface.
- **Polymorphism** — Sealed classes auto-detected. Custom discriminators, migration aliases, default fallback
  types — all supported.

## The Naming

Slumber uses a playful metaphor:

- **Slumber** = serialize. Put your objects to sleep as raw data.
- **Awake** = deserialize. Wake your data back up as typed objects.

## Quick Taste

Polymorphic sealed classes, no configuration:

```kotlin
sealed class Event {
    data class UserCreated(val userId: String) : Event()
    data class UserDeleted(val userId: String, val reason: String?) : Event()
}

val codec = Codec.default

// Slumber a list of mixed types
val data = codec.slumber(listOf(
    Event.UserCreated("alice"),
    Event.UserDeleted("bob", reason = "inactive"),
))
// -> [
//   { "_type": "...UserCreated", "userId": "alice" },
//   { "_type": "...UserDeleted", "userId": "bob", "reason": "inactive" }
// ]

// Awake it back — types are restored automatically
val events = codec.awake<List<Event>>(data)
```

---

### Getting Started {#slumber-getting-started}

# Getting Started

Add the dependency, create a codec, serialize your first object.

## 1. Add the dependency

In your `build.gradle.kts`:

```kotlin
dependencies {
    implementation("io.peekandpoke.ultra:slumber:{{ultraVersion}}")
}
```

Slumber requires **Kotlin reflection** (included transitively) and runs on the **JVM**.

## 2. Create a codec

```kotlin
import io.peekandpoke.ultra.slumber.Codec

// The default codec handles: primitives, data classes, enums, collections,
// sealed classes, the common java.time and kotlinx.datetime types, and MpDateTime types.
val codec = Codec.default
```

## 3. Serialize (slumber)

```kotlin
import io.peekandpoke.ultra.slumber.slumber

data class Address(val city: String, val zip: String)
data class Person(val name: String, val age: Int, val address: Address)

val alice = Person("Alice", 30, Address("Berlin", "10115"))

val data = codec.slumber(alice)
// -> {
//   "name": "Alice",
//   "age": 30,
//   "address": { "city": "Berlin", "zip": "10115" }
// }
```

The result is a `Map<String, Any?>` — not a JSON string. You can pass it to any storage backend, JSON encoder, or
database driver.

## 4. Deserialize (awake)

```kotlin
import io.peekandpoke.ultra.slumber.awake

val input = mapOf(
    "name" to "Bob",
    "age" to 25,
    "address" to mapOf("city" to "Munich", "zip" to "80331"),
)

val person = codec.awake<Person>(input)
// -> Person(name="Bob", age=25, address=Address(city="Munich", zip="80331"))
```

## 5. Round-trip

```kotlin
val original = Person("Alice", 30, Address("Berlin", "10115"))
val restored = codec.awake<Person>(codec.slumber(original))

assert(restored == original) // true
```

## How it handles Kotlin features

### Nullable fields

```kotlin
data class Profile(val name: String, val bio: String?)

// Missing nullable field -> null
codec.awake<Profile>(mapOf("name" to "Alice"))
// -> Profile(name="Alice", bio=null)

// Explicit null -> null
codec.awake<Profile>(mapOf("name" to "Alice", "bio" to null))
// -> Profile(name="Alice", bio=null)

// Invalid data on a nullable field -> error (strict reading)
codec.awake<Profile>(mapOf("name" to "Alice", "bio" to listOf(1, 2, 3)))
// -> AwakerException: Cannot read root.bio: expected String, got List
```

### Default parameters

```kotlin
data class Config(
    val host: String = "localhost",
    val port: Int = 8080,
    val debug: Boolean = false,
)

// Missing fields use defaults
codec.awake<Config>(mapOf("debug" to true))
// -> Config(host="localhost", port=8080, debug=true)

// Empty map -> all defaults
codec.awake<Config>(emptyMap<String, Any>())
// -> Config(host="localhost", port=8080, debug=false)

// Explicit null for a non-null parameter -> its default
codec.awake<Config>(mapOf("port" to null))
// -> Config(host="localhost", port=8080, debug=false)

// A present value that cannot be read -> error, default or not
codec.awake<Config>(mapOf("debug" to "TRUE"))
// -> AwakerException: Cannot read root.debug: expected Boolean, got String
```

A default never hides a bad value: a funktor config Boolean set through an environment variable as `"TRUE"`, `"True"`
or `"1"` fails at startup, as does a number with whitespace (`" 8080"`).

### Conversions

```kotlin
data class Stats(val count: Int, val label: String)

// String "42" -> Int 42, Number 100 -> String "100"
codec.awake<Stats>(mapOf("count" to "42", "label" to 100))
// -> Stats(count=42, label="100")
```

Reading converts only where nothing is lost:

- **Byte, Short, Int, Long:** a number holding the value exactly (`2.0`) or ASCII digits with an optional sign.
  Refused: `1.9`, out-of-range values, NaN, `" 7 "`, `"1e3"`, `"0x10"`.
- **Boolean:** `true`/`false` and the exact strings `"true"`/`"false"`. **Char:** a one-character String.
- **Double, Float:** the nearest value of any number or plain decimal text, as kotlinx does. Exactly `"NaN"`,
  `"Infinity"`, `"-Infinity"` read as the non-finite value. Refused: overflow (`"1e999"`, `1e39` into Float), a
  non-zero value that would become 0 (`"1e-400"`), lenient text (`" 1.5"`, `"1.5d"`).
- **Number:** a number as itself, digit text as a `Long`.
- **An integer beyond the Long range:** the nearest Double for a Double, Float or Number target; refused by every other
  target, `Any`, `String` and `JsonElement` included.
- Text over 2,000 characters for a Double, Float or Number, and a `BigDecimal` of more than about 2,000 digits for any
  numeric target, are refused.

Writing never converts: a value of another type is refused.

---

### Data Classes {#slumber-data-classes}

# Data Classes

Slumber serializes data classes by reflecting on the primary constructor. No annotations needed for standard cases.

## Basic data classes

Every constructor parameter becomes a field in the serialized output:

```kotlin
data class User(val name: String, val age: Int)

val codec = Codec.default

codec.slumber(User("Alice", 30))
// -> { "name": "Alice", "age": 30 }

codec.awake<User>(mapOf("name" to "Bob", "age" to 25))
// -> User(name="Bob", age=25)
```

## Nested data classes

Nesting works recursively:

```kotlin
data class Address(val city: String, val zip: String)
data class Company(val name: String, val hq: Address)
data class Employee(val name: String, val company: Company)

val emp = Employee("Alice", Company("ACME", Address("Berlin", "10115")))

codec.slumber(emp)
// -> {
//   "name": "Alice",
//   "company": {
//     "name": "ACME",
//     "hq": { "city": "Berlin", "zip": "10115" }
//   }
// }
```

## Enums

Enums serialize to their name as a string:

```kotlin
enum class Role { ADMIN, USER, GUEST }
data class Account(val name: String, val role: Role)

codec.slumber(Account("Alice", Role.ADMIN))
// -> { "name": "Alice", "role": "ADMIN" }

codec.awake<Account>(mapOf("name" to "Bob", "role" to "USER"))
// -> Account(name="Bob", role=Role.USER)
```

## Kotlin object singletons

Kotlin `object` singletons are preserved — the same instance is returned on deserialization:

```kotlin
object AppConfig {
    val version = "1.0"
}

val data = codec.slumber(AppConfig)
// -> {} (empty map)

val restored = codec.awake<AppConfig>(data)
// restored === AppConfig (same instance)
```

An `object` writes its `@Slumber.Field` properties and reads only from a map.

## Computed fields with @Slumber.Field

By default, only constructor parameters are serialized. To include computed properties, use `@Slumber.Field`:

```kotlin
import io.peekandpoke.ultra.common.slumber.Slumber

data class Invoice(val items: List<Double>, val taxRate: Double) {
    @Slumber.Field
    val subtotal get() = items.sum()

    @Slumber.Field
    val tax get() = subtotal * taxRate

    @Slumber.Field
    val total get() = subtotal + tax
}

codec.slumber(Invoice(listOf(10.0, 20.0, 30.0), 0.19))
// -> {
//   "items": [10.0, 20.0, 30.0],
//   "taxRate": 0.19,
//   "subtotal": 60.0,
//   "tax": 11.4,
//   "total": 71.4
// }
```

`@Slumber.Field` works on properties, getters, and `lazy` fields. Only serialization is affected — deserialization still
uses the constructor.

## Private constructors

Data classes with private constructors still work — Slumber uses Kotlin reflection to access them:

```kotlin
data class UserId private constructor(val value: String) {
    companion object {
        fun of(raw: String) = UserId(raw.trim().lowercase())
    }
}

// Deserialization bypasses the companion factory
codec.awake<UserId>(mapOf("value" to "ABC-123"))
// -> UserId(value="ABC-123")
```

## Generic data classes

Full generic support — type parameters are preserved through serialization:

```kotlin
data class Wrapper<T>(val value: T)
data class Pair<A, B>(val first: A, val second: B)

codec.awake<Wrapper<Int>>(mapOf("value" to 42))
// -> Wrapper(value=42)

codec.awake<Pair<String, Int>>(mapOf("first" to "hello", "second" to 99))
// -> Pair(first="hello", second=99)
```

## Secrets: Redacted

`Redacted<T>` (`ultra/common`) reads the real value and always writes `Redacted.PLACEHOLDER`:

```kotlin
data class DbConfig(val user: String, val password: Redacted<String>)

codec.slumber(DbConfig("app", Redacted("s3cret")))
// -> { "user": "app", "password": "***redacted***" }
```

Reading the placeholder back fails, under a nullable type or a default too. Use it for configuration, never for a
persisted entity or a DTO the client sends back.

The kotlinx `RedactedSerializer` refuses the placeholder on every kotlinx format: on JSON from the raw token; on other
formats the inner value is read through a wrapper decoder. A serializer that needs the format's own decoder
(kotlinx-hocon `JavaDurationSerializer`, `ConfigMemorySizeSerializer`; kaml `YamlInput`; `CborDecoder`) fails inside a
`Redacted`, and a format's special reading through a value class or a contextual serializer (HOCON duration syntax) is
lost. An inner error is a `SerializationException` with a fixed message, never quoting the input; a missing field stays
a `MissingFieldException` naming the fields.

---

### Polymorphism {#slumber-polymorphism}

# Polymorphism

Slumber auto-detects sealed classes, adds type discriminators, and supports custom identifiers, default fallback types,
and migration aliases.

## Sealed classes, no config

Sealed classes just work. Slumber adds a `_type` discriminator automatically:

```kotlin
sealed class Shape {
    data class Circle(val radius: Double) : Shape()
    data class Rectangle(val width: Double, val height: Double) : Shape()
}

val codec = Codec.default

// Slumber adds "_type" with the fully qualified class name
codec.slumber(Shape.Circle(5.0))
// -> { "_type": "com.example.Shape.Circle", "radius": 5.0 }

// Awake reads "_type" and instantiates the correct subclass
codec.awake<Shape>(mapOf(
    "_type" to "com.example.Shape.Circle",
    "radius" to 5.0,
))
// -> Shape.Circle(radius=5.0)
```

## Custom identifiers with @SerialName

Fully qualified names are verbose. Use `@SerialName` for cleaner discriminator values:

```kotlin
import kotlinx.serialization.SerialName

sealed class Event {
    @SerialName("user.created")
    data class UserCreated(val userId: String) : Event()

    @SerialName("user.deleted")
    data class UserDeleted(val userId: String) : Event()
}

codec.slumber(Event.UserCreated("alice"))
// -> { "_type": "user.created", "userId": "alice" }
```

## Custom discriminator field

Don't want `_type`? Implement `Polymorphic.Parent` on the companion:

```kotlin
sealed class Vehicle {
    companion object : Polymorphic.Parent {
        override val discriminator = "kind"

        // childTypes has no default. Sealed subclasses are found without it;
        // a non-sealed parent lists its children here.
        override val childTypes: Set<KClass<*>> = emptySet()
    }

    data class Car(val seats: Int) : Vehicle() {
        companion object : Polymorphic.Child {
            override val identifier = "car"
        }
    }

    data class Bike(val gears: Int) : Vehicle() {
        companion object : Polymorphic.Child {
            override val identifier = "bike"
        }
    }
}

codec.slumber(Vehicle.Car(5))
// -> { "kind": "car", "seats": 5 }
```

## Default fallback type

When the discriminator is missing or unknown, fall back to a default type:

```kotlin
sealed class Message {
    companion object : Polymorphic.Parent {
        override val defaultType = Text::class

        override val childTypes: Set<KClass<*>> = emptySet()
    }

    data class Text(val body: String) : Message()
    data class Image(val url: String) : Message()
}

// No _type field? Falls back to Text
codec.awake<Message>(mapOf("body" to "Hello!"))
// -> Message.Text(body="Hello!")
```

## Migration aliases with @AdditionalSerialName

Renamed a type? Old discriminator values still work:

```kotlin
sealed class Notification {
    @SerialName("email")
    @AdditionalSerialName("email_notification")  // old name
    @AdditionalSerialName("EmailNotification")   // even older name
    data class Email(val to: String) : Notification()
}

// All three discriminators resolve to the same class:
codec.awake<Notification>(mapOf("_type" to "email", "to" to "a@b.com"))
codec.awake<Notification>(mapOf("_type" to "email_notification", "to" to "a@b.com"))
codec.awake<Notification>(mapOf("_type" to "EmailNotification", "to" to "a@b.com"))
// -> all return Notification.Email(to="a@b.com")
```

## Polymorphic collections

Lists and maps of polymorphic types work naturally:

```kotlin
sealed class Shape {
    data class Circle(val radius: Double) : Shape()
    data class Rectangle(val width: Double, val height: Double) : Shape()
}

data class Drawing(val shapes: List<Shape>)

val drawing = Drawing(listOf(
    Shape.Circle(5.0),
    Shape.Rectangle(10.0, 20.0),
))

val data = codec.slumber(drawing)
// -> { "shapes": [
//     { "_type": "...Circle", "radius": 5.0 },
//     { "_type": "...Rectangle", "width": 10.0, "height": 20.0 }
// ]}

val restored = codec.awake<Drawing>(data)
// -> Drawing with the correct subtypes restored
```

## Nested sealed hierarchies

Sealed hierarchies can be nested — Slumber traverses them correctly:

```kotlin
sealed class Animal {
    sealed class Domestic : Animal() {
        data class Dog(val name: String) : Domestic()
        data class Cat(val name: String) : Domestic()
    }
    sealed class Wild : Animal() {
        data class Wolf(val pack: String) : Wild()
    }
}

// All leaf types serialize and deserialize correctly
codec.awake<Animal>(mapOf(
    "_type" to Animal.Domestic.Dog::class.qualifiedName,
    "name" to "Rex",
))
// -> Animal.Domestic.Dog(name="Rex")
```

## What is checked

- **When the codec is built:** duplicate identifiers or aliases, parents with different discriminators, a property
  named like the discriminator, a `defaultType` that is not a concrete subclass among the parent's children,
  `childTypes` listing the parent or a non-subclass, a generic child whose type parameter the parent cannot bind.
- **On read:** a missing or unknown identifier without a `defaultType`, a non-String discriminator, a value that is not
  an object: `AwakerException`, nullable field too. A missing or unknown identifier sets `unknownDiscriminator`; the
  reason lists the known identifiers.
- **On write:** an enum or value class under a sealed parent, a child its parent cannot reach (unregistered, or behind
  an abstract non-sealed class), an instance of a `Polymorphic.Parent` class itself.
- The discriminator is written as the first key. MongoDB compares embedded documents field by field in order: an
  equality filter or unique index on an embedded polymorphic value does not match documents written with another key
  order. Re-save them, or query by fields.

---

### Collections & Maps {#slumber-collections}

# Collections & Maps

Lists, sets, maps, and nested collections — all with full type awareness.

## Lists and Sets

```kotlin
data class Team(
    val members: List<String>,
    val tags: Set<String>,
)

val codec = Codec.default

codec.slumber(Team(listOf("Alice", "Bob"), setOf("eng", "frontend")))
// -> { "members": ["Alice", "Bob"], "tags": ["eng", "frontend"] }

codec.awake<Team>(mapOf(
    "members" to listOf("Alice", "Bob"),
    "tags" to listOf("eng", "frontend"),
))
// -> Team(members=["Alice", "Bob"], tags={"eng", "frontend"})
```

Slumber supports `List`, `MutableList`, `Set`, `MutableSet`, and `Iterable`. Arrays are automatically converted to Lists
on deserialization.

## Typed collections

Inner types are fully preserved — a `List<Int>` will coerce string values to integers:

```kotlin
data class Scores(val values: List<Int>)

// String "42" is coerced to Int 42
codec.awake<Scores>(mapOf("values" to listOf("42", 100, 7)))
// -> Scores(values=[42, 100, 7])
```

## Collections of data classes

```kotlin
data class User(val name: String, val age: Int)
data class Directory(val users: List<User>)

codec.awake<Directory>(mapOf(
    "users" to listOf(
        mapOf("name" to "Alice", "age" to 30),
        mapOf("name" to "Bob", "age" to 25),
    )
))
// -> Directory(users=[User("Alice", 30), User("Bob", 25)])
```

## Maps

```kotlin
data class Config(val settings: Map<String, Int>)

codec.slumber(Config(mapOf("timeout" to 30, "retries" to 3)))
// -> { "settings": { "timeout": 30, "retries": 3 } }

codec.awake<Config>(mapOf(
    "settings" to mapOf("timeout" to 30, "retries" to 3)
))
// -> Config(settings={"timeout": 30, "retries": 3})
```

Both `Map` and `MutableMap` are supported. Key and value types are preserved through serialization.

## Map keys

Keys are written as JSON object keys: a number, Boolean or Char key as its text, which the key type reads back.

```kotlin
data class Scores(val byYear: Map<Int, Int>)

codec.slumber(Scores(mapOf(2024 to 3)))
// -> { "byYear": { "2024": 3 } }
```

Refused on write (`SlumbererException`): a key that writes as an object, a list or null, a null key, two keys with the
same text. Refused on read (`AwakerException`): two keys that read as the same key (`"1"` and `"+1"` into `Int`).

## Nullable elements

```kotlin
data class NullableItems(val items: List<String?>)

codec.awake<NullableItems>(mapOf(
    "items" to listOf("hello", null, "world")
))
// -> NullableItems(items=["hello", null, "world"])

// Non-nullable List<String> with a null element -> error
data class StrictItems(val items: List<String>)

codec.awake<StrictItems>(mapOf(
    "items" to listOf("hello", null)
))
// -> AwakerException: Cannot read root.items[1]: expected String, got null
```

## Nested collections

```kotlin
data class Matrix(val rows: List<List<Int>>)

codec.awake<Matrix>(mapOf(
    "rows" to listOf(
        listOf(1, 2, 3),
        listOf(4, 5, 6),
    )
))
// -> Matrix(rows=[[1, 2, 3], [4, 5, 6]])
```

---

### Date & Time {#slumber-datetime}

# Date & Time

Slumber supports three datetime libraries out of the box: `java.time`, `kotlinx.datetime`, and Ultra's multiplatform
`MpDateTime`.

## The format

Most datetime types serialize to the same structure:

```json
{
    "ts": 1649116800000,
    "timezone": "Europe/Berlin",
    "human": "2022-04-05T..."
}
```

`ts` is in epoch milliseconds, so anything finer than a millisecond is dropped. `timezone` is the zone of a zoned type
and `"UTC"` for every other type. The `human` field is for debugging — deserialization uses only `ts` and `timezone`.

The exceptions: `LocalTime` and `MpLocalTime` are stored as a number (seconds and milliseconds of the day), `ZoneId`
and `MpTimezone` as a plain string, and `MpLocalTimeSlot` as `{from, duration, to}`.

## java.time types

```kotlin
import java.time.*

val codec = Codec.default

// Instant — absolute point in time
val instant = Instant.ofEpochMilli(1649116800000L)
codec.slumber(instant)
// -> { "ts": 1649116800000, "timezone": "UTC", "human": "2022-04-05T00:00:00Z" }

// ZonedDateTime — instant + timezone
val zdt = ZonedDateTime.ofInstant(instant, ZoneId.of("Europe/Berlin"))
codec.slumber(zdt)
// -> { "ts": 1649116800000, "timezone": "Europe/Berlin", "human": "2022-04-05T02:00+02:00[Europe/Berlin]" }

// LocalDate — date without time, stored as start-of-day UTC
val date = LocalDate.of(2022, 4, 5)
codec.slumber(date)
// -> { "ts": 1649116800000, "timezone": "UTC", "human": "2022-04-05T00:00Z[UTC]" }

// LocalDateTime — date + time without timezone, stored as UTC
val dateTime = LocalDateTime.of(2022, 4, 5, 10, 30, 0)
codec.slumber(dateTime)
// -> { "ts": 1649154600000, "timezone": "UTC", "human": "2022-04-05T10:30Z[UTC]" }

// LocalTime — time of day, stored as second-of-day
val time = LocalTime.of(14, 30, 15)
codec.slumber(time)
// -> 52215 (seconds since midnight)
```

Supported `java.time` types: `Instant`, `ZonedDateTime`, `LocalDate`, `LocalDateTime`, `LocalTime`, `ZoneId`, and
`java.util.Date`.

## kotlinx.datetime types

```kotlin
import kotlinx.datetime.*

val codec = Codec.default

// LocalDate
val date = LocalDate(2022, Month.APRIL, 5)
codec.slumber(date)
// -> { "ts": 1649116800000, "timezone": "UTC", "human": "2022-04-05T00:00:00Z" }

// LocalDateTime
val dateTime = LocalDateTime(2022, Month.APRIL, 5, 10, 30, 0)
codec.slumber(dateTime)
// -> { "ts": ..., "timezone": "UTC", "human": "..." }
```

Supported `kotlinx.datetime` types: `LocalDate` and `LocalDateTime`.

## MpDateTime types (Ultra multiplatform)

Ultra's own multiplatform datetime types use the same formats:

```kotlin
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.datetime.Month

val codec = Codec.default

val instant = MpLocalDate.of(2022, Month.APRIL, 5)
    .atStartOfDay(MpTimezone.UTC)
    .toInstant()

codec.slumber(instant)
// -> { "ts": 1649116800000, "timezone": "UTC", "human": "2022-04-05T00:00:00.000Z" }
```

Supported MpDateTime types: `MpInstant`, `MpZonedDateTime`, `MpLocalDate`, `MpLocalDateTime`, `MpLocalTime`,
`MpLocalTimeSlot`, `MpTimezone`.

## DateTime in data classes

```kotlin
data class Event(
    val name: String,
    val startTime: Instant,
    val endTime: Instant?,
)

val event = Event(
    name = "Conference",
    startTime = Instant.ofEpochMilli(1649116800000L),
    endTime = null,
)

codec.slumber(event)
// -> {
//   "name": "Conference",
//   "startTime": { "ts": 1649116800000, "timezone": "UTC", "human": "..." },
//   "endTime": null
// }
```

## Timezone preservation

`ZonedDateTime` preserves the original timezone through serialization:

```kotlin
val berlin = ZonedDateTime.ofInstant(
    Instant.ofEpochMilli(1649116800000L),
    ZoneId.of("Europe/Berlin"),
)

val restored = codec.awake<ZonedDateTime>(codec.slumber(berlin))
// restored.zone == ZoneId.of("Europe/Berlin")
```

## Reading rules

- `ts` must be a whole number within +/-8.64e15 ms (the JavaScript `Date` range), on read and on write. A fractional
  `ts`, NaN or Infinity does not load; slumbering a value beyond the range (`Instant.MAX`, `LocalDate.MAX`) is a
  `SlumbererException`. `LocalTime` and `MpLocalTime` refuse fractions and NaN too.
- The local types (`MpLocalDate`, `MpLocalDateTime`, kotlinx and java.time `LocalDate`/`LocalDateTime`) read `ts` in
  UTC and ignore the stored `timezone`.
- `MpTimezone` reads only zones kotlinx knows (the JDK's tzdata); ids over 64 characters and `"SYSTEM"` are refused.
  Writing an id this JVM does not know is a `SlumbererException`.

Documents with a `ts` outside the range (older versions saturated far-future dates to `Long.MAX_VALUE`) no longer
load. Find them per date field before upgrading:

```text
// AQL
FOR d IN <collection>
  FILTER d.<field>.ts > 8640000000000000 OR d.<field>.ts < -8640000000000000
  RETURN d._key

// MongoDB
db.<collection>.find(
  { $or: [ { "<field>.ts": { $gt: 8640000000000000 } }, { "<field>.ts": { $lt: -8640000000000000 } } ] },
  { _id: 1 },
)
```

---

### Error Handling {#slumber-error-handling}

# Error Handling

Slumber reads strictly and reports a failure in one line, with the path to it.

## Strict reading

A present value that cannot be read is an `AwakerException`, at any depth and in every position (field, list element,
map key or value), under a nullable type and under a parameter with a default too. Only a null or a missing key gives
null or the default. An explicit null for a non-null parameter with a default takes the default. A stored document
holding an unreadable value no longer loads; a REST body with one is a 400. There is no lenient mode.

```kotlin
data class Profile(val name: String, val bio: String? = null)

codec.awake<Profile>(mapOf("name" to "Alice"))                      // -> Profile(name="Alice", bio=null)
codec.awake<Profile>(mapOf("name" to "Alice", "bio" to null))       // -> Profile(name="Alice", bio=null)
codec.awake<Profile>(mapOf("name" to "Alice", "bio" to listOf(1)))
// -> AwakerException: Cannot read root.bio: expected String, got List
```

## The message

One line, `Cannot read <path>: <reason>` (`Cannot write ...` when slumbering), never quoting the input:

```kotlin
// Cannot read root.company.address.zip: expected String, got null
// Cannot read root.items[1]: expected Int, got null
// Cannot read root.tags["k"]: expected Int, got null
// Cannot read root: missing field 'age'
// Cannot read root.box: amount must not be negative           (a constructor's require)
// Cannot read root: its constructor threw UnsupportedOperationException
```

## Exception types

```kotlin
// A RuntimeException: catch (e: Exception) catches it
open class SlumberException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class AwakerException(
    message: String,
    val logs: List<String>,       // diagnostics, not in the message
    val rootType: KType?,
    val input: Any?,              // the input itself: may be a secret, do not log it
    val recoverable: Boolean = true,
    val path: String? = null,     // root.items[3].price
    val expectedType: KType? = null,
    val reason: String? = null,
    cause: Throwable? = null,     // e.g. what a constructor threw
) : SlumberException(message, cause) {
    var constructorFailure: Boolean      // a constructor threw; the cause is what it threw
    var unknownDiscriminator: Boolean    // a polymorphic discriminator is missing or unknown
}

class SlumbererException(
    message: String,
    val input: Any?,
    val path: String? = null,
    val reason: String? = null,
    cause: Throwable? = null,
) : SlumberException(message, cause)
```

Read `path`, `expectedType` and `reason`; do not parse the message. A type no module handles still throws
`IllegalStateException` for a present value.

- **Constructors:** one that throws gives an `AwakerException` with the failure as `cause` and `constructorFailure`
  set; an optional field's default does not hide it. A JVM `Error` passes unchanged.
- **Depth:** `SlumberConfig.maxDepth` (default 256) counts containers (objects, lists, maps). A container enclosed by
  more, and a cycle in an object graph, is an `AwakerException` / `SlumbererException`, not a `StackOverflowError`.

---

### Custom Modules {#slumber-custom-modules}

# Custom Modules

Teach Slumber to handle your own types by implementing `SlumberModule`. No annotation processors — just an interface.

## How modules work

A `SlumberConfig` holds an ordered list of `SlumberModule`s. When Slumber needs to serialize or deserialize a type, it
asks each module in order. The first module to return a non-null handler wins.

```kotlin
interface SlumberModule {
    fun getAwaker(type: KType, attributes: TypedAttributes): Awaker?
    fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer?
}
```

Return `null` to pass — "I don't handle this type." Return an `Awaker` or `Slumberer` to claim it.

## Example: Custom Money type

```kotlin
data class Money(val amount: Long, val currency: String)

object MoneyModule : SlumberModule {

    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? {
        if (type.classifier != Money::class) return null

        return type.wrapIfNonNull(object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Money? {
                val map = data as? Map<*, *> ?: return null
                val amount = (map["amount"] as? Number)?.toLong() ?: return null
                val currency = map["currency"] as? String ?: return null
                return Money(amount, currency)
            }
        })
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? {
        if (type.classifier != Money::class) return null

        return type.wrapIfNonNull(object : Slumberer {
            override fun slumber(data: Any?, context: Slumberer.Context): Any? {
                val money = data as? Money ?: return null
                return mapOf("amount" to money.amount, "currency" to money.currency)
            }
        })
    }
}
```

## Registering a custom module

```kotlin
// Prepend to give your module highest priority
val config = SlumberConfig.default.prependModules(MoneyModule)
val codec = config.codec()

// Now Money is handled by your module
codec.slumber(Money(1099, "EUR"))
// -> { "amount": 1099, "currency": "EUR" }

codec.awake<Money>(mapOf("amount" to 1099, "currency" to "EUR"))
// -> Money(amount=1099, currency="EUR")
```

## wrapIfNonNull

Notice the `type.wrapIfNonNull(awaker)` call. This is a helper on `SlumberModule` that wraps your awaker in a
`NonNullAwaker` when the type is non-nullable. This ensures that:

- `Money` (non-nullable) — throws `AwakerException` if your awaker returns null
- `Money?` (nullable): a null reads as null. A present value your awaker turns into null is an `AwakerException`
  all the same: the engine checks that for every module.

Always use `wrapIfNonNull` unless you have a specific reason not to.

## Module ordering

Modules are queried in order. Use `prependModules` when your module should override built-in behavior, and
`appendModules` when it's a fallback:

```kotlin
// Override: your module takes priority over built-in handlers
val overriding = SlumberConfig.default.prependModules(MoneyModule)

// Fallback: your module only handles types the built-in modules don't
val fallback = SlumberConfig.default.appendModules(FallbackModule)
```

## Passing context via attributes

Modules receive `TypedAttributes` — a typed key-value store. Use this to pass runtime context:

```kotlin
// Define a typed key
val DatabaseKey = TypedKey<Database>("database")

// Add it to the config
val config = SlumberConfig.default
    .prependModules(MyDbModule)
    .plusAttributes(TypedAttributes.of { add(DatabaseKey, myDatabase) })

// Read it from the context, at awake time
object MyDbModule : SlumberModule {
    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? {
        if (type.classifier != MyRef::class) return null

        return type.wrapIfNonNull(object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Any? {
                val db = context.attributes[DatabaseKey] ?: return null
                return db.resolve(data) // your own lookup
            }
        })
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
}
```

Read attributes from the `context`, not in `getAwaker`: the config caches what a module returns per type, and
`plusAttributes` keeps that cache.

This is how the Vault and Karango integrations work — they pass `Database` and `EntityCache` references through
attributes, and Vault's `RefCodec` reads them from the context to resolve entity references when awaking.

## The default module stack

`SlumberConfig.default` includes these modules in order:

1. **MpDateTimeModule** — Ultra's multiplatform datetime types
2. **KotlinxTimeModule** — kotlinx.datetime types
3. **JavaTimeModule** — java.time types
4. **BuiltInModule** — primitives, strings, collections, maps, data classes, enums, sealed classes, singletons

DateTime modules come first because they handle specific types that the BuiltInModule would otherwise catch as generic
data classes.

---
