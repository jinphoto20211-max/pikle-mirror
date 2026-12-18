package com.naeun.picklemirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v0.3.0-poc 레이아웃 회귀 테스트.
 *  - 공기계 탭에 접이식 `🧪 가상화면 PoC (Shizuku)` 카드가 있고, 첫 화면(고급 설정 밖)에 노출된다.
 *  - 카드 안에 Shizuku 상태/권한·연결, 가상화면 크기 입력, 생성/전체 끄기, 목록 컨테이너, 패키지 입력,
 *    주소 표시가 있다.
 *  - 뷰어 고급 설정에 화면 채널(공기계 / 가상화면 1·2) 라디오가 있다.
 */
class V030LayoutTest {

    private fun layoutFile(name: String): File {
        val candidates = listOf(
            "src/main/res/layout/$name",
            "app/src/main/res/layout/$name",
            "../app/src/main/res/layout/$name"
        )
        for (path in candidates) {
            val f = File(path)
            if (f.isFile) return f
        }
        fail("$name 을 찾지 못했습니다. 작업 디렉터리: " + File(".").absolutePath)
        throw AssertionError("unreachable")
    }

    private fun parse(name: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(layoutFile(name))
    }

    private fun findById(doc: Document, id: String): Element? {
        val all = doc.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            if (el.getAttribute("android:id") == "@+id/$id" || el.getAttribute("android:id") == "@id/$id") return el
        }
        return null
    }

    private fun isDescendantOf(node: Element, ancestorId: String): Boolean {
        var cur: org.w3c.dom.Node? = node.parentNode
        while (cur != null) {
            val el = cur as? Element
            if (el != null && el.getAttribute("android:id") == "@+id/$ancestorId") return true
            cur = cur.parentNode
        }
        return false
    }

    @Test
    fun senderPanelHasCollapsibleVirtualDisplayPocCard() {
        val doc = parse("activity_main.xml")
        val card = findById(doc, "vdCard")
        val header = findById(doc, "vdHeader")
        val body = findById(doc, "vdBody")
        assertNotNull("@id/vdCard 가 없습니다", card)
        assertNotNull("@id/vdHeader 가 없습니다", header)
        assertNotNull("@id/vdBody 가 없습니다", body)

        assertTrue("vdCard 는 panelSender 안에 있어야 한다", isDescendantOf(card!!, "panelSender"))
        assertTrue("vdCard 는 첫 화면(고급 설정 밖)에 노출", !isDescendantOf(card, "senderAdvanced"))
        assertEquals("true", header!!.getAttribute("android:clickable"))
        assertTrue("헤더 문구에 가상화면 PoC 표시", header.getAttribute("android:text").contains("가상화면 PoC"))
        assertTrue("헤더 문구에 Shizuku 표시", header.getAttribute("android:text").contains("Shizuku"))
        assertTrue("본문은 카드 안", isDescendantOf(body!!, "vdCard"))
        assertEquals("기본 접힘", "gone", body.getAttribute("android:visibility"))
    }

    @Test
    fun pocBodyHasShizukuAndDisplayControls() {
        val doc = parse("activity_main.xml")
        for (id in listOf(
            "textVdShizukuStatus",
            "btnVdShizukuPermission", "btnVdShizukuReconnect",
            "inputVdWidth", "inputVdHeight",
            "textVdApiStatus", "btnVdCreate", "btnVdApiStop",
            "vdListContainer", "inputVdPackage", "textVdAddresses"
        )) {
            val el = findById(doc, id)
            assertNotNull("@id/$id 가 없습니다", el)
            assertTrue("@id/$id 는 vdBody 안에 있어야 한다", isDescendantOf(el!!, "vdBody"))
        }
        for (id in listOf("btnVdShizukuPermission", "btnVdShizukuReconnect", "btnVdCreate", "btnVdApiStop")) {
            val el = findById(doc, id)!!
            assertEquals("@id/$id 클릭 가능", "true", el.getAttribute("android:clickable"))
            assertEquals("@id/$id 포커스 가능", "true", el.getAttribute("android:focusable"))
        }
        val stop = findById(doc, "btnVdApiStop")!!
        assertEquals("@drawable/bg_danger", stop.getAttribute("android:background"))
        assertEquals("@color/on_danger", stop.getAttribute("android:textColor"))
        assertTrue(stop.getAttribute("android:text").contains("끄기"))
        val create = findById(doc, "btnVdCreate")!!
        assertTrue(create.getAttribute("android:text").contains("생성"))
        assertEquals("LinearLayout", findById(doc, "vdListContainer")!!.tagName)
        assertEquals("TextView", findById(doc, "textVdAddresses")!!.tagName)
    }

    @Test
    fun viewerAdvancedHasChannelRadios() {
        val doc = parse("activity_main.xml")
        for (id in listOf("groupChannel", "radioChannelMain", "radioChannelVd1", "radioChannelVd2")) {
            val el = findById(doc, id)
            assertNotNull("@id/$id 가 없습니다", el)
            assertTrue("@id/$id 는 viewerAdvanced 안에 있어야 한다", isDescendantOf(el!!, "viewerAdvanced"))
        }
        assertTrue(findById(doc, "radioChannelVd1")!!.getAttribute("android:text").contains("가상화면 1"))
        assertTrue(findById(doc, "radioChannelVd2")!!.getAttribute("android:text").contains("가상화면 2"))
        assertTrue(findById(doc, "radioChannelMain")!!.getAttribute("android:text").contains("공기계"))
    }

    @Test
    fun headerShowsPocVersion() {
        val doc = parse("activity_main.xml")
        val all = doc.getElementsByTagName("TextView")
        var found = false
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            if (el.getAttribute("android:text").contains("v0.3.0-poc")) found = true
        }
        assertTrue("헤더에 v0.3.0-poc 표시", found)
    }
}
