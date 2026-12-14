package dev.forcetower.candela.ass

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/**
 * Media3's subtitle parsing, except ASS / SSA when libass is available: those reach
 * [AssSubtitleRenderer] as raw samples (embedded tracks) or whole files (sidecars) instead of
 * being flattened into plain cues.
 */
class AssSubtitleParserFactory(private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory()) : SubtitleParser.Factory {
    override fun supportsFormat(format: Format): Boolean =
        !(format.sampleMimeType == MimeTypes.TEXT_SSA && LibAss.isAvailable) && delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int = delegate.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser = delegate.create(format)
}
