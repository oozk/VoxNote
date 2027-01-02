@file:Suppress("PackageDirectoryMismatch")
package androidx.test.ext.junit.runners

import androidx.test.core.app.ApplicationProvider
import org.junit.runners.BlockJUnit4ClassRunner
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.Statement

/** A new app with empty folders for every test. */
class AndroidJUnit4(type: Class<*>) : BlockJUnit4ClassRunner(type) {
    override fun methodBlock(method: FrameworkMethod): Statement = object : Statement() {
        override fun evaluate() {
            ApplicationProvider.app = null
            try { super@AndroidJUnit4.methodBlock(method).evaluate() } finally { ApplicationProvider.app?.filesDir?.parentFile?.deleteRecursively(); ApplicationProvider.app = null }
        }
    }
}
