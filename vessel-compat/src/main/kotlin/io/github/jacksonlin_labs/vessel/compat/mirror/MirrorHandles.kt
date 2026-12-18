/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

import io.github.jacksonlin_labs.vessel.hook.HiddenApis
import java.lang.reflect.Field
import java.lang.reflect.Method

/** Raised when a mirrored member is used on a device outside its declared SDK range. */
class MirrorUnavailableException(message: String) : RuntimeException(message)

enum class MemberKind { INSTANCE_FIELD, STATIC_FIELD, METHOD, STATIC_METHOD }

/**
 * Base class for a hidden-class accessor. Subclasses are annotated [MirrorClass] and
 * declare their members as handle properties:
 *
 * ```
 * @MirrorClass("android.app.ActivityThread")
 * object ActivityThreadMirror : Mirror() {
 *     val sPackageManager = staticField<Any>("sPackageManager")
 * }
 * ```
 *
 * The owning class name and SDK range come from the [MirrorClass] annotation — a single
 * source of truth shared by the runtime, the `verifyMirrors` task, and the KSP generator.
 * The framework `Class` is loaded once, lazily, through the active bypass.
 */
abstract class Mirror {
    private val meta: MirrorClass =
        this::class.java.getAnnotation(MirrorClass::class.java)
            ?: error("${this::class.java.name} must be annotated @MirrorClass")

    val className: String get() = meta.value
    val sinceSdk: Int get() = meta.sinceSdk
    val untilSdk: Int get() = meta.untilSdk

    val type: Class<*> by lazy { HiddenApis.current.findClass(className) }

    /**
     * Load a framework class by name through the active bypass. Used only to name a hidden class
     * as a method parameter type when declaring a [method]/[staticMethod] handle (loading a class
     * is not hidden-API-gated; only member access is), keeping even that reference string-based.
     */
    protected fun cls(name: String): Class<*> = HiddenApis.current.findClass(name)

    protected fun <T> instanceField(name: String, sinceSdk: Int = this.sinceSdk, untilSdk: Int = this.untilSdk) =
        InstanceFieldHandle<T>(this, name, sinceSdk, untilSdk)

    protected fun <T> staticField(name: String, sinceSdk: Int = this.sinceSdk, untilSdk: Int = this.untilSdk) =
        StaticFieldHandle<T>(this, name, sinceSdk, untilSdk)

    protected fun method(name: String, vararg parameterTypes: Class<*>, sinceSdk: Int = this.sinceSdk, untilSdk: Int = this.untilSdk) =
        MethodHandle(this, name, arrayOf(*parameterTypes), sinceSdk, untilSdk, isStatic = false)

    protected fun staticMethod(name: String, vararg parameterTypes: Class<*>, sinceSdk: Int = this.sinceSdk, untilSdk: Int = this.untilSdk) =
        MethodHandle(this, name, arrayOf(*parameterTypes), sinceSdk, untilSdk, isStatic = true)

    /** The member handles this accessor declares, discovered reflectively. Used by the verifier. */
    fun handles(): List<MemberHandle> =
        javaClass.declaredFields
            .filter { MemberHandle::class.java.isAssignableFrom(it.type) }
            .map { it.isAccessible = true; it.get(this) as MemberHandle }
}

/** Common range check + reflective-member caching for every handle. */
sealed class MemberHandle(
    protected val mirror: Mirror,
    val memberName: String,
    val sinceSdk: Int,
    val untilSdk: Int,
) {
    abstract val kind: MemberKind

    /** True if this member is declared to exist on [sdk]. */
    fun appliesTo(sdk: Int): Boolean = sdk in sinceSdk..untilSdk

    /**
     * Force reflective resolution of the underlying member, bypassing the SDK-range check,
     * so the verifier can confirm the member exists on a framework jar whose level the
     * caller has already pinned. Throws if the member is absent.
     */
    abstract fun resolveMember()

    protected fun assertAvailable() {
        val level = SdkLevel.current
        if (level < sinceSdk || level > untilSdk) {
            throw MirrorUnavailableException(
                "${mirror.className}.$memberName is declared for API $sinceSdk..$untilSdk " +
                    "but was used on API $level. Add an accessor variant for this level in vessel-compat.",
            )
        }
    }
}

class InstanceFieldHandle<T>(mirror: Mirror, name: String, sinceSdk: Int, untilSdk: Int) :
    MemberHandle(mirror, name, sinceSdk, untilSdk) {
    override val kind get() = MemberKind.INSTANCE_FIELD
    private val field: Field by lazy { HiddenApis.current.declaredField(mirror.type, memberName) }
    override fun resolveMember() { field }

    @Suppress("UNCHECKED_CAST")
    fun get(receiver: Any): T { assertAvailable(); return field.get(receiver) as T }
    fun set(receiver: Any, value: T?) { assertAvailable(); field.set(receiver, value) }
}

class StaticFieldHandle<T>(mirror: Mirror, name: String, sinceSdk: Int, untilSdk: Int) :
    MemberHandle(mirror, name, sinceSdk, untilSdk) {
    override val kind get() = MemberKind.STATIC_FIELD
    private val field: Field by lazy { HiddenApis.current.declaredField(mirror.type, memberName) }
    override fun resolveMember() { field }

    @Suppress("UNCHECKED_CAST")
    fun get(): T { assertAvailable(); return field.get(null) as T }
    fun set(value: T?) { assertAvailable(); field.set(null, value) }
}

class MethodHandle(
    mirror: Mirror,
    name: String,
    private val parameterTypes: Array<Class<*>>,
    sinceSdk: Int,
    untilSdk: Int,
    private val isStatic: Boolean,
) : MemberHandle(mirror, name, sinceSdk, untilSdk) {
    override val kind get() = if (isStatic) MemberKind.STATIC_METHOD else MemberKind.METHOD
    private val method: Method by lazy { HiddenApis.current.declaredMethod(mirror.type, memberName, parameterTypes) }
    override fun resolveMember() { method }

    /** Invoke on [receiver] (ignored, pass `null`, for a static method). */
    fun invoke(receiver: Any?, vararg args: Any?): Any? {
        assertAvailable()
        return method.invoke(if (isStatic) null else receiver, *args)
    }
}
