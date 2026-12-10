## Mutator — Immutable Data Mutation

### Overview {#mutator-overview}

# Mutator — Type-Safe Mutation of Immutable Data

KSP-generated code for mutating deeply nested immutable Kotlin data classes. No `copy()` chains.
Changes propagate automatically from any depth back to the root.

**Status: experimental.** Not yet proven in production; the generated API may change between releases.

## Setup

```kotlin
plugins {
    id("com.google.devtools.ksp") version "<ksp-version>"
}

dependencies {
    implementation("io.peekandpoke.mutator:core:<version>")
    ksp("io.peekandpoke.mutator:ksp:<version>")
}
```

In a multiplatform module, add the processor per target that compiles `@Mutable` classes, e.g.
`add("kspJvm", "io.peekandpoke.mutator:ksp:<version>")`.

## The problem Mutator solves

Kotlin's immutable data classes are great, but updating nested fields is painful:

```kotlin
val updated = person.copy(
    address = person.address.copy(
        city = person.address.city.copy(
            name = "Springfield"
        )
    )
)
```

With Mutator:

```kotlin
val updated = person.mutate {
    address.city.name = "Springfield"
}
```

## How it works

1. Annotate data classes with `@Mutable`
2. KSP generates `.mutator()` and `.mutate { }` extension functions
3. Generated accessors propagate changes automatically via `onChange` callbacks

```kotlin
@Mutable
data class Address(val street: String, val city: String, val zip: String)

@Mutable
data class Person(val name: String, val address: Address)

// One-shot mutation — returns a new immutable Person
val updated = person.mutate {
    name = "Jane"
    address.street = "Oak Ave"
}

// Long-lived mutator — accumulates changes
val mutator = person.mutator()
mutator.name = "Jane"
mutator.address.street = "Oak Ave"
mutator.isModified()  // true
val result = mutator.get()
```

## Two accessor styles

For each primary constructor parameter, KSP generates one of:

**Simple get/set** (for types that get no mutator: primitives, strings, types neither `@Mutable` nor discovered by a `deep` class, and collections of those):

```kotlin
inline var Mutator<Address>.street
    get() = get().street
    set(v) = modifyIfChanged(get().street, v) { it.copy(street = v) }
```

**Sub-mutator** (for types that get a mutator, and lists, sets and maps of them; deep mutation with change propagation):

```kotlin
inline val Mutator<Person>.address
    get() = get().address.mutator()
        .onChange { address -> modifyValue { get().copy(address = address) } }
```

## Collections

Lists, Sets, and Maps of @Mutable types get collection mutators:

```kotlin
@Mutable
data class AddressBook(val addresses: List<Address>)

val updated = book.mutate {
    addresses[0].street = "Elm St"   // deep mutation into list element
    addresses.add(newAddress)         // add(element) extension; ListMutator is a MutableList<Mutator<T>>
    addresses.removeAt(1)
}
```

Generated collection mutators: `List<T>.mutator()`, `Set<T>.mutator()`, `Map<K, T>.mutator()`.

`subList()` returns a read-only snapshot, not a view. An element mutator drops its writes when its row was
reordered, removed or written by something else (another element mutator, `set`, a reset or a replaced list). Each access of a generated list property builds a new `ListMutator`, so an element mutator kept
from an earlier access can bring back a row removed through a later one.

## @Mutable(deep = true | false)

Controls whether the processor transitively discovers referenced types:

```kotlin
// Default: deep = true — discovers all referenced types recursively
@Mutable
data class Person(val address: Address)
// Address gets a mutator even without its own @Mutable annotation

// Shallow: deep = false — only this class, no auto-discovery
@Mutable(deep = false)
data class Order(
    val id: String,
    val meta: ExternalConfig,    // simple get/set (not in processing set)
    val address: Address,        // .mutator() accessor (Address IS @Mutable)
)
```

With `deep = false`, referenced types only get `.mutator()` accessors if they are independently `@Mutable`
or pulled in by another `deep = true` class. Otherwise they get simple get/set.

**Trigger pattern** for external types you don't own:

```kotlin
@Mutable(deep = true)
data class TriggerMutators(val ext: SomeExternalLibraryType)
// SomeExternalLibraryType now gets a mutator generated
```

## @NotMutable

Explicitly prevents mutator generation, even for transitively discovered types:

```kotlin
@NotMutable
data class Secret(val key: String)

@Mutable
data class Config(val secret: Secret)
// secret gets simple get/set — Secret is excluded from processing
```

## Dirty tracking

```kotlin
val mutator = address.mutator()
mutator.isModified()    // false
mutator.street = "Oak"
mutator.isModified()    // true
mutator.commit()        // accept as new baseline
mutator.isModified()    // false
mutator.reset()         // revert to initial value
```

## Structural equality

If a mutation of a data class results in a value equal to the initial, Mutator returns the exact same instance.
Collection mutators work on a copy of the collection, so their own value is never the same instance:

```kotlin
val result = address.mutate { street = address.street }
result === address  // true — same reference
```

## Sealed classes

Sealed classes and their subtypes are supported:

```kotlin
@Mutable
sealed interface Shape {
    data class Circle(val radius: Double) : Shape
    data class Rect(val w: Double, val h: Double) : Shape
}

// Filter mutators by subtype
val circles = shapes.mutator().filterMutatorsOf<Shape.Circle>()
```

## Usage patterns

The docs page "Examples" walks through: a nested form bound to one mutator, save / discard with
`isModified()` / `commit()` / `reset()`, before/after comparison, editing a list of items, structural identity
for cheap re-rendering (an unchanged value keeps its instance), and polymorphic list editing with
`filterMutatorsOf<T>()`.

## Plugin system

The KSP processor is plugin-extensible via `ServiceLoader`:

- `MutatorKspPlugin.vetoesType()` — block generation for specific types
- `MutatorKspPlugin.generatesMutatorFor()` / `generateMutatorFor()` — claim a type and generate its code
- `MutatorKspPlugin.generatesMutatorFieldFor()` — decide whether a property gets a sub-mutator accessor instead of get/set
- `MutatorKspPlugins.isInProcessingSet(declaration)` — query whether a type will get a mutator generated

Built-in plugins:

- `BuiltInPlatformTypesVetoingPlugin` — vetoes `kotlin.*`, `java.*`, primitives, String
- `BuiltInMutableObjectsPlugin` — generates mutators for data classes and sealed types
