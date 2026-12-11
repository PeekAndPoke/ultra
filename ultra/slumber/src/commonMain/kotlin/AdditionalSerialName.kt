package io.peekandpoke.ultra.slumber

/**
 * Registers an additional, READ-ONLY serial name for a polymorphic child.
 *
 * Awaking accepts the alias as a type discriminator; slumbering always writes the primary identifier
 * (`Polymorphic.Child.identifier`, else `@SerialName`, else the qualified class name) and never an
 * alias. That is what makes it a rename-compatibility tool: old data keeps deserializing while new
 * data is written under the new name. Repeatable, so a type may carry several aliases. An alias equal to another
 * child's identifier is an error when the parent's codec is built.
 *
 * On a PROPERTY it is not read yet: property aliases are a planned feature (ULTRA-00340 decision 48).
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.CLASS)
@Repeatable
annotation class AdditionalSerialName(val value: String)
