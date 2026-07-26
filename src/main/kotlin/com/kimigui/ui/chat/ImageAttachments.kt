package com.kimigui.ui.chat

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Image
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import com.intellij.ui.components.JBScrollPane

/** An image pasted or dropped into the composer, waiting to be sent. */
class ImageAttachment(val image: BufferedImage) {

    /** PNG-encodes the image (the wire format for `image` content blocks). */
    fun toBase64Png(): String {
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return Base64.getEncoder().encodeToString(out.toByteArray())
    }

    companion object {
        const val MIME_TYPE = "image/png"
    }
}

/** One thumbnail; delete badge is optional, click previews by default. */
internal class ThumbnailView(
    attachment: ImageAttachment,
    onDelete: (() -> Unit)?,
    onPreview: (() -> Unit)? = null,
) : JPanel(null) {

    init {
        val size = 64
        preferredSize = Dimension(size, size)
        isOpaque = false

        if (onDelete != null) {
            // Delete badge first: with no layout manager, children are painted
            // last-index-first, so index 0 ends up on top and receives clicks.
            val delete = object : JBLabel(AllIcons.Actions.Close, JBLabel.CENTER) {
                override fun paintComponent(g: Graphics) {
                    g.color = JBColor(0xD8D8D8, 0x4C4C4C)
                    g.fillOval(0, 0, width - 1, height - 1)
                    super.paintComponent(g)
                }
            }.apply {
                setBounds(size - 18, 0, 18, 18)
                isOpaque = false
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                toolTipText = "Remove"
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        e.consume()
                        onDelete()
                    }
                })
            }
            add(delete)
        }

        val thumb = object : JComponent() {
            init {
                setBounds(0, 0, size, size)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                toolTipText = "Click to preview"
            }

            override fun paintComponent(g: Graphics) {
                val iw = attachment.image.width
                val ih = attachment.image.height
                val scale = minOf(size.toDouble() / iw, size.toDouble() / ih)
                val w = (iw * scale).toInt().coerceAtLeast(1)
                val h = (ih * scale).toInt().coerceAtLeast(1)
                g.color = JBColor(0xE9E9E9, 0x3C3F41)
                g.fillRoundRect(0, 0, size - 1, size - 1, 8, 8)
                g.drawImage(attachment.image, (size - w) / 2, (size - h) / 2, w, h, null)
            }
        }
        thumb.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                (onPreview ?: { ImagePreviewDialog(this@ThumbnailView, attachment.image).show() })()
            }
        })
        add(thumb)
    }
}

/** Strip of image thumbnails shown above the input; hidden while empty. */
class AttachmentsPanel(
    private val onPreview: (ImageAttachment) -> Unit,
) : JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)) {

    private val attachments = mutableListOf<ImageAttachment>()

    init {
        isOpaque = false
        isVisible = false
        border = JBUI.Borders.empty(2, 0)
    }

    fun add(attachment: ImageAttachment) {
        attachments.add(attachment)
        rebuild()
    }

    /** Returns all attachments and clears the strip (called on send). */
    fun drain(): List<ImageAttachment> {
        val copy = attachments.toList()
        attachments.clear()
        rebuild()
        return copy
    }

    private fun rebuild() {
        removeAll()
        attachments.forEach { attachment ->
            add(ThumbnailView(
                attachment = attachment,
                onDelete = {
                    attachments.remove(attachment)
                    rebuild()
                },
                onPreview = { onPreview(attachment) },
            ))
        }
        isVisible = attachments.isNotEmpty()
        revalidate()
        repaint()
    }
}

/** Modal large-preview dialog for one attachment. */
class ImagePreviewDialog(parent: JComponent, private val image: BufferedImage) : DialogWrapper(parent, true) {

    init {
        title = "Image Preview"
        setOKButtonText("Close")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val maxW = 800
        val maxH = 600
        val scale = minOf(maxW.toDouble() / image.width, maxH.toDouble() / image.height, 1.0)
        val w = (image.width * scale).toInt().coerceAtLeast(1)
        val h = (image.height * scale).toInt().coerceAtLeast(1)
        val pane = JPanel(BorderLayout()).apply {
            add(JBLabel(javax.swing.ImageIcon(image.getScaledInstance(w, h, Image.SCALE_SMOOTH))), BorderLayout.CENTER)
        }
        return JBScrollPane(pane).apply {
            preferredSize = Dimension(w.coerceAtMost(maxW) + 8, h.coerceAtMost(maxH) + 8)
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        }
    }
}
