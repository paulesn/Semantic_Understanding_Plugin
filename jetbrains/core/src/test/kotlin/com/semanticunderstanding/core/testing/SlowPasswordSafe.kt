package com.semanticunderstanding.core.testing

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.ide.passwordSafe.PasswordSafe
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Password safe that answers no request before [answer] is called, like a keychain asking the user for a password. */
class SlowPasswordSafe(private val delegate: PasswordSafe) : PasswordSafe() {

    private val unlocked = CountDownLatch(1)

    /** Lets all current and future requests continue. */
    fun answer() = unlocked.countDown()

    override fun get(attributes: CredentialAttributes): Credentials? {
        unlocked.await(10, TimeUnit.SECONDS)
        return delegate.get(attributes)
    }

    override fun set(attributes: CredentialAttributes, credentials: Credentials?) = delegate.set(attributes, credentials)

    override fun set(attributes: CredentialAttributes, credentials: Credentials?, memoryOnly: Boolean) =
        delegate.set(attributes, credentials, memoryOnly)

    override fun isPasswordStoredOnlyInMemory(attributes: CredentialAttributes, credentials: Credentials) =
        delegate.isPasswordStoredOnlyInMemory(attributes, credentials)

    override var isRememberPasswordByDefault: Boolean by delegate::isRememberPasswordByDefault

    override val isMemoryOnly: Boolean get() = delegate.isMemoryOnly
}
