@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.wonderly.omnivox

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlock
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/** Passwords as Keychain generic-password items (service "Omnivox"). */
actual object Secrets {
    private const val SERVICE = "Omnivox"

    actual val available = true

    /** A query for account's item; the caller adds to it and releases it. */
    private fun query(account: String): CFMutableDictionaryRef? {
        val q = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        CFDictionaryAddValue(q, kSecClass, kSecClassGenericPassword)
        add(q, kSecAttrService, SERVICE)
        add(q, kSecAttrAccount, account)
        return q
    }

    /** Adds an Objective-C value (NSString, NSData); the dictionary retains it. */
    private fun add(q: CFMutableDictionaryRef?, key: CFTypeRef?, value: Any) {
        val v = CFBridgingRetain(value)
        CFDictionaryAddValue(q, key, v)
        CFRelease(v)
    }

    actual fun get(account: String): String? = memScoped {
        val q = query(account)
        CFDictionaryAddValue(q, kSecReturnData, kCFBooleanTrue)
        CFDictionaryAddValue(q, kSecMatchLimit, kSecMatchLimitOne)
        val out = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(q, out.ptr)
        CFRelease(q)
        if (status != errSecSuccess) return null
        val data = CFBridgingRelease(out.value) as? NSData ?: return null
        NSString.create(data, NSUTF8StringEncoding)?.toString()
    }

    actual fun put(account: String, secret: String?) {
        val q = query(account)
        SecItemDelete(q)
        CFRelease(q)
        if (secret == null) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        val data: NSData = (secret as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: return
        val a = query(account)
        add(a, kSecValueData, data)
        CFDictionaryAddValue(a, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlock)
        val status = SecItemAdd(a, null)
        CFRelease(a)
        if (status != errSecSuccess) println("password not saved: Keychain status $status")
    }
}
