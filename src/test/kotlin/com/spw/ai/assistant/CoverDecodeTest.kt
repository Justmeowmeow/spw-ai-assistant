package com.spw.ai.assistant

import java.awt.image.BufferedImage
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import javax.imageio.ImageReadParam
import javax.imageio.ImageReader
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadata
import javax.imageio.spi.IIORegistry
import javax.imageio.spi.ImageReaderSpi
import javax.imageio.stream.ImageInputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class CoverDecodeTest {
    @Test
    fun `cover preparation completely decodes exactly once before building thumbnail`() {
        val original = ImageIO.getImageReadersByFormatName("png").next().let { reader ->
            reader.originatingProvider.also { reader.dispose() }
        }
        val reads = AtomicInteger()
        val counted = object : ImageReaderSpi() {
            override fun getFormatNames() = arrayOf("png")
            override fun getInputTypes(): Array<Class<*>> = arrayOf(ImageInputStream::class.java)
            override fun canDecodeInput(source: Any) = original.canDecodeInput(source)
            override fun getDescription(locale: Locale?) = "Counting PNG fixture"
            override fun createReaderInstance(extension: Any?): ImageReader = CountingReader(this, original.createReaderInstance(), reads)
        }
        val registry = IIORegistry.getDefaultInstance()
        registry.registerServiceProvider(counted)
        registry.setOrdering(ImageReaderSpi::class.java, counted, original)
        try {
            val image = BufferedImage(640, 320, BufferedImage.TYPE_INT_RGB)
            val bytes = java.io.ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
            image.flush()
            val asset = AuraCoverTools.decode(bytes)
            assertEquals(640, asset.width)
            assertEquals(320, asset.height)
            assertEquals(1, reads.get(), "生成缩略图不得重新完整解码原图")
        } finally {
            registry.deregisterServiceProvider(counted)
        }
    }

    private class CountingReader(provider: ImageReaderSpi, private val delegate: ImageReader, private val reads: AtomicInteger) : ImageReader(provider) {
        override fun setInput(input: Any?, seekForwardOnly: Boolean, ignoreMetadata: Boolean) {
            super.setInput(input, seekForwardOnly, ignoreMetadata)
            delegate.setInput(input, seekForwardOnly, ignoreMetadata)
        }
        override fun getWidth(imageIndex: Int) = delegate.getWidth(imageIndex)
        override fun getHeight(imageIndex: Int) = delegate.getHeight(imageIndex)
        override fun getNumImages(allowSearch: Boolean) = delegate.getNumImages(allowSearch)
        override fun getImageTypes(imageIndex: Int): MutableIterator<ImageTypeSpecifier> = delegate.getImageTypes(imageIndex)
        override fun getStreamMetadata(): IIOMetadata? = delegate.streamMetadata
        override fun getImageMetadata(imageIndex: Int): IIOMetadata? = delegate.getImageMetadata(imageIndex)
        override fun read(imageIndex: Int, param: ImageReadParam?): BufferedImage {
            reads.incrementAndGet()
            return delegate.read(imageIndex, param)
        }
        override fun dispose() { delegate.dispose(); super.dispose() }
    }
}
