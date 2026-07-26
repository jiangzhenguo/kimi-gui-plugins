package com.kimigui.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import com.vladsch.flexmark.ext.gfm.strikethrough.StrikethroughExtension
import com.vladsch.flexmark.ext.tables.TablesExtension
import com.vladsch.flexmark.html.HtmlRenderer
import com.vladsch.flexmark.parser.Parser
import com.vladsch.flexmark.util.data.MutableDataSet
import java.awt.Color

/** Renders Markdown to simple HTML suitable for [javax.swing.JEditorPane]. */
object MarkdownRenderer {

    private val options = MutableDataSet().apply {
        set(Parser.EXTENSIONS, listOf(TablesExtension.create(), StrikethroughExtension.create()))
    }
    private val parser: Parser = Parser.builder(options).build()
    private val renderer: HtmlRenderer = HtmlRenderer.builder(options).build()

    private fun hex(color: Color): String = "#%02x%02x%02x".format(color.red, color.green, color.blue)

    fun render(markdown: String): String {
        val body = renderer.render(parser.parse(markdown))
        val fg = hex(UIUtil.getLabelForeground())
        val codeBg = hex(if (JBColor.isBright()) JBColor(0xF2F2F2, 0x2B2B2B) else JBColor(0x3C3F41, 0x3C3F41))
        val link = hex(JBColor(0x2470B3, 0x589DF6))
        val fontSize = UIUtil.getLabelFont().size
        return """
            <html><head><style>
            body { font-family: sans-serif; font-size: ${fontSize}pt; color: $fg; margin: 2px; }
            code { background-color: $codeBg; font-family: monospace; font-size: ${fontSize - 1}pt; }
            pre { background-color: $codeBg; padding: 6px; }
            pre code { background-color: $codeBg; }
            a { color: $link; }
            table, th, td { border: 1px solid $fg; border-collapse: collapse; padding: 2px; }
            </style></head><body>$body</body></html>
        """.trimIndent()
    }
}
