package com.naeun.picklemirror

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 레이아웃 XML 안전성 회귀 테스트 (v0.2.1).
 *
 * v0.2.0 실기 크래시: `overlay_card.xml` 의 `<TextureView android:background="#000000">` 가
 * inflate 되는 순간
 * `UnsupportedOperationException: TextureView doesn't support displaying a background drawable`
 * 로 OverlayService 가 그대로 죽었다.
 *
 * `TextureView` 는 `setBackground()` / `android:background` 를 지원하지 않으므로
 * (1) 모든 레이아웃이 well-formed 인지,
 * (2) 어떤 레이아웃에서도 TextureView 에 background 속성이 붙지 않았는지
 * 를 `./gradlew test` 에서 확인해 같은 크래시가 다시 들어오지 않게 막는다.
 */
class LayoutXmlSafetyTest {

    /** 단위테스트 작업 디렉터리(app 모듈)를 기준으로 res/layout 폴더를 찾는다. */
    private fun layoutDir(): File {
        val candidates = listOf(
            "src/main/res/layout",
            "app/src/main/res/layout",
            "../app/src/main/res/layout"
        )
        for (path in candidates) {
            val dir = File(path)
            if (dir.isDirectory) return dir
        }
        fail("res/layout 폴더를 찾지 못했습니다. 작업 디렉터리: " + File(".").absolutePath)
        throw AssertionError("unreachable")
    }

    private fun layoutFiles(): List<File> {
        val dir = layoutDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }?.sortedBy { it.name }.orEmpty()
        assertTrue("레이아웃 XML 이 하나도 없습니다: " + dir.absolutePath, files.isNotEmpty())
        return files
    }

    private fun parse(file: File): Document {
        val factory = DocumentBuilderFactory.newInstance()
        // Android 레이아웃은 xmlns:android 를 쓰지만 외부 DTD 를 받아오지 않게 한다.
        factory.isNamespaceAware = false
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(file)
    }

    @Test
    fun allLayoutsAreWellFormed() {
        for (file in layoutFiles()) {
            assertNotNull("레이아웃 파싱 실패: ${file.name}", parse(file).documentElement)
        }
    }

    @Test
    fun noTextureViewHasBackground() {
        val violations = mutableListOf<String>()
        for (file in layoutFiles()) {
            val doc = parse(file)
            val nodes = doc.getElementsByTagName("TextureView")
            for (i in 0 until nodes.length) {
                val view = nodes.item(i) as Element
                val attr = view.getAttributeNode("android:background")
                    ?: view.getAttributeNode("background")
                if (attr != null) {
                    violations += "${file.name}: @${view.getAttribute("android:id")} " +
                        "android:background=\"${attr.value}\""
                }
            }
        }
        assertTrue(
            "TextureView 는 배경 drawable 을 지원하지 않습니다 " +
                "(inflate 시 UnsupportedOperationException 으로 서비스가 죽음). " +
                "부모 뷰에 배경을 주세요. 위반:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    /** 0.2.1 수정 내용 자체를 고정한다 — 검은 바탕은 부모 imageHolder 가 담당한다. */
    @Test
    fun overlayCardKeepsBlackBackdropOnImageHolder() {
        val file = layoutFiles().firstOrNull { it.name == "overlay_card.xml" }
        assertNotNull("overlay_card.xml 이 없습니다", file)
        val doc = parse(file!!)

        val holders = doc.getElementsByTagName("FrameLayout")
        var imageHolder: Element? = null
        for (i in 0 until holders.length) {
            val el = holders.item(i) as Element
            if (el.getAttribute("android:id") == "@+id/imageHolder") imageHolder = el
        }
        assertNotNull("overlay_card.xml 에 @id/imageHolder FrameLayout 이 없습니다", imageHolder)
        val holder = imageHolder!!
        assertTrue(
            "imageHolder 가 검은 배경을 갖고 있어야 TextureView/ImageView 뒤가 검게 보입니다",
            holder.getAttribute("android:background") == "#000000"
        )

        val textures = doc.getElementsByTagName("TextureView")
        var video: Element? = null
        for (i in 0 until textures.length) {
            val el = textures.item(i) as Element
            if (el.getAttribute("android:id") == "@+id/videoView") video = el
        }
        assertNotNull("overlay_card.xml 에 @id/videoView TextureView 가 없습니다", video)
        val videoView = video!!
        assertTrue(
            "@id/videoView 는 background 속성 없이 inflate 되어야 합니다",
            !videoView.hasAttribute("android:background") && !videoView.hasAttribute("background")
        )
    }
}
