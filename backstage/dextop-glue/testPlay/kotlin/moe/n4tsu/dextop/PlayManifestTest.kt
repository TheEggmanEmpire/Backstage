package moe.n4tsu.dextop

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element

class PlayManifestTest {
    @Test
    fun mergedManifestContainsNoAccessibilityService() {
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(System.getProperty("backstage.mergedPlayManifest")))
        val services = manifest.getElementsByTagName("service")
        val serviceElements = (0 until services.length).map { services.item(it) as Element }
        for (service in serviceElements) {
            val name = service.androidAttribute("name")
            assertFalse(name, service.androidAttribute("permission") == "android.permission.BIND_ACCESSIBILITY_SERVICE")
            assertFalse(name, service.hasNamedElement("action", "android.accessibilityservice.AccessibilityService"))
            assertFalse(name, service.hasNamedElement("meta-data", "android.accessibilityservice"))
        }
        val desktop = serviceElements.single { it.androidAttribute("name") == "moe.n4tsu.dextop.MirrorService" }
        assertEquals("false", desktop.androidAttribute("exported"))
        assertEquals("specialUse", desktop.androidAttribute("foregroundServiceType"))
    }

    private fun Element.androidAttribute(name: String) =
        getAttributeNS("http://schemas.android.com/apk/res/android", name)

    private fun Element.hasNamedElement(tag: String, name: String): Boolean {
        val elements = getElementsByTagName(tag)
        return (0 until elements.length).any { (elements.item(it) as Element).androidAttribute("name") == name }
    }
}
