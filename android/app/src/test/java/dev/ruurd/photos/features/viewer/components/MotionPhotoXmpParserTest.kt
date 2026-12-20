package dev.ruurd.photos.features.viewer.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPhotoXmpParserTest {

    @Test
    fun `parses container directory motion photo`() {
        val video = MotionPhotoXmpParser.parse(CONTAINER_XMP, FILE_SIZE)

        assertEquals(LocalMotionVideo(startOffset = FILE_SIZE - 2048L, length = 2048L, targetMs = null), video)
    }

    @Test
    fun `parses legacy micro video offset`() {
        val video = MotionPhotoXmpParser.parse(LEGACY_XMP, FILE_SIZE)

        assertEquals(LocalMotionVideo(startOffset = FILE_SIZE - 512L, length = 512L, targetMs = 2_500L), video)
    }

    @Test
    fun `container presentation timestamp is microseconds to milliseconds`() {
        val xmp = CONTAINER_XMP.replace(
            "GCamera:MotionPhotoVersion=\"1\"",
            "GCamera:MotionPhotoVersion=\"1\" GCamera:MotionPhotoPresentationTimestampUs=\"1500000\"",
        )

        val video = MotionPhotoXmpParser.parse(xmp, FILE_SIZE)

        assertEquals(1_500L, video?.targetMs)
    }

    @Test
    fun `prefers container over legacy`() {
        // Legacy attributes ride on the same rdf:Description so the packet stays one valid document.
        val xmp = CONTAINER_XMP.replace(
            "GCamera:MotionPhotoVersion=\"1\"",
            "GCamera:MotionPhotoVersion=\"1\" GCamera:MicroVideo=\"1\" GCamera:MicroVideoOffset=\"512\"",
        )

        val video = MotionPhotoXmpParser.parse(xmp, FILE_SIZE)

        assertEquals(LocalMotionVideo(startOffset = FILE_SIZE - 2048L, length = 2048L, targetMs = null), video)
    }

    @Test
    fun `container timestamp wins over legacy timestamp when both present`() {
        val xmp = CONTAINER_XMP.replace(
            "GCamera:MotionPhotoVersion=\"1\"",
            "GCamera:MotionPhotoVersion=\"1\" " +
                "GCamera:MotionPhotoPresentationTimestampUs=\"1500000\" " +
                "GCamera:MicroVideo=\"1\" " +
                "GCamera:MicroVideoOffset=\"512\" " +
                "GCamera:MicroVideoPresentationTimestampUs=\"2500000\"",
        )

        val video = MotionPhotoXmpParser.parse(xmp, FILE_SIZE)

        assertEquals(1_500L, video?.targetMs)
    }

    @Test
    fun `non-positive sentinel timestamps are ignored`() {
        val xmpWithNegative = CONTAINER_XMP.replace(
            "GCamera:MotionPhotoVersion=\"1\"",
            "GCamera:MotionPhotoVersion=\"1\" GCamera:MotionPhotoPresentationTimestampUs=\"-1\"",
        )
        assertNull(MotionPhotoXmpParser.parse(xmpWithNegative, FILE_SIZE)?.targetMs)

        val xmpWithFallback = CONTAINER_XMP.replace(
            "GCamera:MotionPhotoVersion=\"1\"",
            "GCamera:MotionPhotoVersion=\"1\" " +
                "GCamera:MotionPhotoPresentationTimestampUs=\"-1\" " +
                "GCamera:MicroVideoPresentationTimestampUs=\"2500000\"",
        )
        assertEquals(2_500L, MotionPhotoXmpParser.parse(xmpWithFallback, FILE_SIZE)?.targetMs)
    }

    @Test
    fun `returns null for null, blank, or malformed xmp`() {
        assertNull(MotionPhotoXmpParser.parse(null, FILE_SIZE))
        assertNull(MotionPhotoXmpParser.parse("", FILE_SIZE))
        assertNull(MotionPhotoXmpParser.parse("not xml at all", FILE_SIZE))
        assertNull(
            MotionPhotoXmpParser.parse(CONTAINER_XMP.replace("Item:Length=\"2048\"", "Item:Length=\"0\""), FILE_SIZE),
        )
    }

    @Test
    fun `returns null when range exceeds file size`() {
        assertNull(
            MotionPhotoXmpParser.parse(CONTAINER_XMP.replace("Item:Length=\"2048\"", "Item:Length=\"3000000\""), FILE_SIZE),
        )
        assertNull(MotionPhotoXmpParser.parse(LEGACY_XMP.replace("GCamera:MicroVideoOffset=\"512\"", "GCamera:MicroVideoOffset=\"3000000\""), FILE_SIZE))
    }

    @Test
    fun `parses child-element style motion item`() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999-02-22-rdf-syntax-ns#">
                <rdf:Description rdf:about=""
                    xmlns:Container="http://ns.google.com/photos/1.0/container/"
                    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
                    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                  GCamera:MotionPhotoPresentationTimestampUs="1500000">
                  <Container:Directory>
                    <rdf:Seq>
                      <rdf:li>
                        <Container:Item>
                          <Item:Semantic>MotionPhoto</Item:Semantic>
                          <Item:Mime>video/mp4</Item:Mime>
                          <Item:Length>2048</Item:Length>
                        </Container:Item>
                      </rdf:li>
                    </rdf:Seq>
                  </Container:Directory>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val video = MotionPhotoXmpParser.parse(xmp, FILE_SIZE)

        assertEquals(LocalMotionVideo(startOffset = FILE_SIZE - 2048L, length = 2048L, targetMs = 1_500L), video)
    }

    @Test
    fun `uppercase mime still matches video mp4`() {
        val xmp = CONTAINER_XMP.replace("Item:Mime=\"video/mp4\"", "Item:Mime=\"VIDEO/MP4\"")

        val video = MotionPhotoXmpParser.parse(xmp, FILE_SIZE)

        assertEquals(LocalMotionVideo(startOffset = FILE_SIZE - 2048L, length = 2048L, targetMs = null), video)
    }

    @Test
    fun `ignores padding attribute and extra directory items`() {
        val xmp = CONTAINER_XMP.replace(
            "</rdf:Seq>",
            """<rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="Trailing" Item:Mime="image/jpeg" Item:Length="1"/></rdf:li></rdf:Seq>""",
        )

        val video = MotionPhotoXmpParser.parse(xmp, FILE_SIZE)

        assertEquals(LocalMotionVideo(startOffset = FILE_SIZE - 2048L, length = 2048L, targetMs = null), video)
    }

    @Test
    fun `ignores motion photo item with non-video mime`() {
        val xmp = CONTAINER_XMP.replace(
            "Item:Mime=\"video/mp4\"",
            "Item:Mime=\"image/jpeg\"",
        )

        assertNull(MotionPhotoXmpParser.parse(xmp, FILE_SIZE))
    }

    private companion object {
        const val FILE_SIZE = 2_000_000L

        // Structure mirrors a real Pixel `.MP` motion photo XMP packet, including the GainMap item
        // that must be filtered out and the timestamp attribute on the outer rdf:Description.
        val CONTAINER_XMP = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about=""
                    xmlns:Container="http://ns.google.com/photos/1.0/container/"
                    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
                    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                  GCamera:MotionPhoto="1"
                  GCamera:MotionPhotoVersion="1">
                  <Container:Directory>
                    <rdf:Seq>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item
                          Item:Semantic="Primary"
                          Item:Mime="image/jpeg"/>
                      </rdf:li>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item
                          Item:Semantic="GainMap"
                          Item:Mime="image/jpeg"
                          Item:Length="38076"/>
                      </rdf:li>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item
                          Item:Mime="video/mp4"
                          Item:Semantic="MotionPhoto"
                          Item:Length="2048"
                          Item:Padding="0"/>
                      </rdf:li>
                    </rdf:Seq>
                  </Container:Directory>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val LEGACY_XMP = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about=""
                    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                  GCamera:MicroVideo="1"
                  GCamera:MicroVideoOffset="512"
                  GCamera:MicroVideoPresentationTimestampUs="2500000"/>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
    }
}
