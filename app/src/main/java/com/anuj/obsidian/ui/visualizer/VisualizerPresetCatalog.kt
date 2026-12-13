package com.anuj.obsidian.ui.visualizer

import android.util.Log
import androidx.compose.ui.graphics.Color
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VisualizerCategory(val displayName: String, val isGpuShader: Boolean = false) {
    SPECTRUM_BARS("Spectrum Bars"),
    CIRCULAR_RADIAL("Circular & Radial"),
    WAVEFORMS_CURVES("Waves & Oscilloscopes"),
    PARTICLES_CONSTELLATIONS("Particles & Stars"),
    RETRO_NEON("Cyberpunk & Retro"),
    AUDIOPHILE_ANALOG("VU Meters & Analog"),
    SACRED_GEOMETRY("Sacred Geometry"),
    OBSIDIAN_MILKDROP("Obsidian GPU MilkDrop"),
    SUPER_REALISTIC_3D("Super Realistic 3D"),
    OBSIDIAN_FLUID("Obsidian Fluid Dynamics", true),
    GEOMETRIC_KALEIDO("Kaleido & Fractals", true),
    COSMIC_NEBULA("Cosmic & Nebulae", true),
    DIGITAL_MATRIX("Matrix & Cyber Rain", true),
    ORGANIC_PLASMA("Organic Plasma Blobs", true),
    HARMONIC_RINGS("Harmonic Cymatics"),
    MINIMAL_AMBIENT("Minimalist Ambient"),

    // 20 Previous Distinct Rendering Algorithms
    TUNNEL_ZOOM_WARP("Tunnel & Perspective Zoom"),
    ROTATING_STARFIELD("Rotating Starfield & Warp", true),
    VORONOI_CELLULAR("Voronoi & Cellular Mesh"),
    FLAME_FIRE_FRACTAL("Flame & Fire Fractal"),
    WATER_SURFACE_RIPPLE("Rippling Water & Waves"),
    STROBING_GRID_TESSERACT("Strobing Grid & Tesseract"),
    SPIRAL_GALAXY_ARMS("Spiral Galaxy & Cosmic Arms"),
    LISSAJOUS_PERSISTENCE("Lissajous Laser & Trails"),
    RORSCHACH_BUTTERFLY("Rorschach & Butterfly Symmetry"),
    BEAT_FLASH_BLOOM("Supernova & Flash Bloom"),
    AURORA_PLASMA_CURTAINS("Aurora Borealis Plasma", true),
    SACRED_MANDALA_MORPH("Sacred Mandala Morpher"),
    QUANTUM_INTERFERENCE("Quantum Wave Interference"),
    ELECTRIC_TESLA_LIGHTNING("Tesla Lightning & Arcs"),
    CRYSTAL_PRISM_DISPERSION("Crystal Prism & Dispersion"),
    BLACK_HOLE_ACCRETION("Black Hole & Accretion Vortex"),
    MOBIUS_SOUNDWAVE_RIBBON("Möbius Soundwave Ribbon"),
    SONAR_RADAR_SWEEP("Retro Radar & Sonar Sweep"),
    CYBER_SPIROGRAPH_LASER("Cybernetic Laser Spirograph"),
    CHLADNI_ACOUSTIC_PLATE("Chladni Resonance Plate"),

    // 16 New Genuinely Distinct Rendering Algorithms
    MANDELBROT_JULIA_ZOOM("Mandelbrot & Julia Zoom", true),
    DNA_HELIX_ROTATION("DNA Helix Rotation"),
    WIREFRAME_TERRAIN_FLYOVER("Wireframe Terrain Flyover"),
    MOIRE_INTERFERENCE_RINGS("Moiré Interference Rings", true),
    LIQUID_CHROME_MORPH("Liquid Chrome Morph", true),
    BEAT_FIREWORKS_BURST("Beat Fireworks Burst", true),
    CELLULAR_AUTOMATON_LIFE("Cellular Automaton Life", true),
    CIRCUIT_BOARD_PULSE("Circuit Board Pulse", true),
    SOLAR_FLARE_PLASMA("Solar Flare Plasma", true),
    STAINED_GLASS_SHATTER("Stained Glass Shatter", true),
    WORMHOLE_PORTAL_RING("Wormhole Portal Ring", true),
    NEURAL_NETWORK_PULSE("Neural Network Pulse"),
    INK_DROP_DIFFUSION("Ink Drop Diffusion", true),
    VIBRATING_STRING_HARMONICS("Vibrating String Harmonics"),
    ORIGAMI_GEOMETRIC_UNFOLD("Origami Geometric Unfold"),
    SUPERNOVA_RADIAL_BURST("Supernova Radial Burst", true)
}

enum class GeometryMode {
    DEFAULT, LINEAR, RADIAL, POLAR, SPIRAL, LISSAJOUS, GRID, FRACTAL
}

enum class SymmetryMode {
    NONE, BILATERAL, QUAD, HEXAGONAL, OCTAGONAL, KALEIDOSCOPE
}

enum class VisualizerTransitionMode {
    INSTANT,      // Switch presets immediately
    FADE,         // Crossfade between presets
    SCROLL,       // Slide transition
    DISSOLVE      // Pixel-dissolve effect
}

class VisualizerTransitioner {
    private var currentPresetId = 0
    private var targetPresetId = 0
    private var transitionProgress = 0f
    private var transitionMode = VisualizerTransitionMode.FADE
    private var transitionDuration = 1000L  // 1 second
    private var startTime = 0L

    fun setTargetPreset(presetId: Int, mode: VisualizerTransitionMode = VisualizerTransitionMode.FADE) {
        targetPresetId = presetId
        transitionMode = mode
        startTime = System.currentTimeMillis()
    }

    fun updateTransition(): Float {
        if (currentPresetId == targetPresetId) return 1f

        val elapsed = System.currentTimeMillis() - startTime
        transitionProgress = (elapsed / transitionDuration.toFloat()).coerceIn(0f, 1f)

        if (transitionProgress >= 1f) {
            currentPresetId = targetPresetId
        }

        return when (transitionMode) {
            VisualizerTransitionMode.INSTANT -> if (transitionProgress >= 1f) 1f else 0f
            VisualizerTransitionMode.FADE -> transitionProgress
            VisualizerTransitionMode.SCROLL -> {
                if (transitionProgress < 0.5f) {
                    (transitionProgress * 2f) * (transitionProgress * 2f)
                } else {
                    1f - (2f * (1f - transitionProgress)) * (2f * (1f - transitionProgress)) / 2f
                }
            }
            VisualizerTransitionMode.DISSOLVE -> {
                val t = 1f - transitionProgress
                1f - (t * t * t)
            }
        }
    }

    fun isTransitioning(): Boolean = currentPresetId != targetPresetId
}

@androidx.compose.runtime.Immutable
data class VisualizerPreset(
    val id: Int,
    val name: String,
    val category: VisualizerCategory,
    val description: String,
    val primaryColor: Color,
    val secondaryColor: Color,
    val geometryMode: GeometryMode = GeometryMode.DEFAULT,
    val symmetryMode: SymmetryMode = SymmetryMode.NONE,
    val motionSpeed: Float = 1.0f,
    val sensitivity: Float = 1.0f,
    val particleCount: Int = 36,
    val glowIntensity: Float = 0.5f,
    val beatResponse: Float = 1.0f,
    val accentColor: Color = Color(0xFFFFD700)
) {
    fun withColorMode(
        colorMode: String,
        themePrimary: Color,
        themeSecondary: Color,
        customPrimary: Color,
        customSecondary: Color
    ): VisualizerPreset {
        return when (colorMode.uppercase()) {
            "APP_THEME" -> copy(primaryColor = themePrimary, secondaryColor = themeSecondary)
            "CUSTOM" -> copy(primaryColor = customPrimary, secondaryColor = customSecondary)
            else -> this
        }
    }
}

object VisualizerLibrary {
    private val palette = listOf(
        Color(0xFF1DB954), Color(0xFFFFD700), Color(0xFF00E5FF), Color(0xFFFF2A85),
        Color(0xFFFF7A00), Color(0xFFB388FF), Color(0xFFFF3D00), Color(0xFF2979FF),
        Color(0xFFAEEA00), Color(0xFFFF4081), Color(0xFF00B0FF), Color(0xFF76FF03),
        Color(0xFFFF6D00), Color(0xFFE040FB), Color(0xFF18FFFF), Color(0xFFFF5252),
        Color(0xFF00E676), Color(0xFFFFAB00), Color(0xFF651FFF), Color(0xFF00B8D4),
        Color(0xFFFF1744), Color(0xFF3D5AFE), Color(0xFFC6FF00), Color(0xFFFF9100),
        Color(0xFF00E5FF), Color(0xFFD500F9), Color(0xFF00F5FF), Color(0xFFFF3366),
        Color(0xFF7C4DFF), Color(0xFF00E6FF), Color(0xFFFFD600), Color(0xFF64DD17)
    )

    private val presetsLock = Any()

    @Volatile
    private var presetsInitialized = false

    private val _presets = mutableListOf<VisualizerPreset>()
    private val _customPresets = mutableMapOf<Int, VisualizerPreset>()
    private val _parsedPresets = mutableMapOf<Int, ParsedMilkdropPreset>()

    private val _presetsStateFlow = MutableStateFlow<List<VisualizerPreset>>(emptyList())
    val presetsStateFlow: StateFlow<List<VisualizerPreset>> = _presetsStateFlow.asStateFlow()

    init {
        synchronized(presetsLock) {
            try {
                initializePresets()
                presetsInitialized = true
            } catch (e: Throwable) {
                Log.e("VisualizerLibrary", "Failed to initialize presets in init: ${e.message}", e)
                createFallbackPreset()
                presetsInitialized = true
            }
            _presetsStateFlow.value = _presets.toList()
        }
    }

    private fun updatePresetsState() {
        synchronized(presetsLock) {
            val all = _presets.toList() + _customPresets.values.toList()
            _presetsStateFlow.value = all
        }
    }

    val presets: List<VisualizerPreset>
        get() {
            if (!presetsInitialized) {
                synchronized(presetsLock) {
                    if (!presetsInitialized) {
                        try {
                            initializePresets()
                            presetsInitialized = true
                        } catch (e: Throwable) {
                            Log.e("VisualizerLibrary", "Failed to initialize presets: ${e.message}", e)
                            createFallbackPreset()
                            presetsInitialized = true
                        }
                    }
                }
            }
            return synchronized(presetsLock) {
                if (_presets.isEmpty()) {
                    createFallbackPreset()
                }
                val list = _presets.toList() + _customPresets.values.toList()
                if (_presetsStateFlow.value.isEmpty()) {
                    _presetsStateFlow.value = list
                }
                list
            }
        }

    fun registerCustomPresets(parsedPresets: List<ParsedMilkdropPreset>) {
        synchronized(presetsLock) {
            Log.d("VisualizerLibrary", "Registering ${parsedPresets.size} custom presets")

            for (parsed in parsedPresets) {
                try {
                    val preset = VisualizerPreset(
                        id = parsed.preset.id,
                        name = parsed.name,
                        category = VisualizerCategory.OBSIDIAN_MILKDROP,
                        description = if (parsed.description.isNotEmpty()) "${parsed.description} (${parsed.author})" else "Custom preset by ${parsed.author}",
                        primaryColor = parsed.preset.primaryColor,
                        secondaryColor = parsed.preset.secondaryColor,
                        accentColor = parsed.preset.accentColor,
                        particleCount = 64,
                        motionSpeed = 1.0f,
                        sensitivity = 1.0f,
                        beatResponse = 1.0f,
                        glowIntensity = 1.0f
                    )

                    _customPresets[parsed.preset.id] = preset
                    _parsedPresets[parsed.preset.id] = parsed
                } catch (e: Throwable) {
                    Log.e("VisualizerLibrary", "Failed to register preset ${parsed.name}: ${e.message}")
                }
            }

            updatePresetsState()
            Log.d("VisualizerLibrary", "Successfully registered ${_customPresets.size} custom presets. Total available: ${_presetsStateFlow.value.size}")
        }
    }

    fun getParsedPresetFast(id: Int): ParsedMilkdropPreset? {
        return synchronized(presetsLock) {
            val direct = _parsedPresets[id]
            if (direct != null) return direct

            val targetPreset = _customPresets[id]
                ?: _presets.find { it.id == id && it.category == VisualizerCategory.OBSIDIAN_MILKDROP }
            if (targetPreset != null) {
                val byName = _parsedPresets.values.find { it.name.equals(targetPreset.name, ignoreCase = true) }
                if (byName != null) return byName
            }

            val builtinPreset = MilkdropPresetLibrary.presets.find { it.id == id }
            if (builtinPreset != null) {
                val demo = ParsedMilkdropPreset(
                    name = builtinPreset.name,
                    author = builtinPreset.author,
                    description = builtinPreset.description,
                    sourceFile = null,
                    preset = builtinPreset,
                    presetIR = null,
                    rawMilkContent = null
                )
                _parsedPresets[id] = demo
                return demo
            }
            null
        }
    }

    fun getParsedPreset(id: Int): ParsedMilkdropPreset? {
        return synchronized(presetsLock) {
            val direct = _parsedPresets[id]
            if (direct != null) {
                if (direct.presetIR == null) {
                    val milkToParse = if (!direct.rawMilkContent.isNullOrBlank()) {
                        direct.rawMilkContent
                    } else {
                        CustomMilkdropManager.generateBuiltinMilkContent(direct.preset)
                    }
                    val parsedIr = try {
                        MilkdropPresetParser.parse(milkToParse, direct.name, direct.sourceFile)
                    } catch (e: Throwable) {
                        Log.w("VisualizerLibrary", "Failed to parse preset IR for ${direct.name}: ${e.message}")
                        null
                    }
                    if (parsedIr != null) {
                        val enriched = direct.copy(presetIR = parsedIr)
                        _parsedPresets[id] = enriched
                        return enriched
                    }
                }
                return direct
            }

            val targetPreset = _customPresets[id] ?: _presets.find { it.id == id && it.category == VisualizerCategory.OBSIDIAN_MILKDROP }
            if (targetPreset != null) {
                val byName = _parsedPresets.values.find { it.name.equals(targetPreset.name, ignoreCase = true) }
                if (byName != null) return byName
            }

            val builtinPreset = MilkdropPresetLibrary.presets.find { it.id == id }
            if (builtinPreset != null) {
                val demoContent = CustomMilkdropManager.generateBuiltinMilkContent(builtinPreset)
                val ir = try {
                    MilkdropPresetParser.parse(demoContent, builtinPreset.name, null)
                } catch (e: Throwable) {
                    Log.w("VisualizerLibrary", "Failed to parse built-in demo preset ${builtinPreset.name}: ${e.message}")
                    null
                }
                val demo = ParsedMilkdropPreset(
                    name = builtinPreset.name,
                    author = builtinPreset.author,
                    description = builtinPreset.description,
                    sourceFile = null,
                    preset = builtinPreset,
                    presetIR = ir,
                    rawMilkContent = null
                )
                _parsedPresets[id] = demo
                return demo
            }

            null
        }
    }

    fun getCustomPresets(): List<VisualizerPreset> {
        return synchronized(presetsLock) {
            _customPresets.values.toList()
        }
    }

    fun getImportedMilkdropPresets(): List<VisualizerPreset> {
        return synchronized(presetsLock) {
            val imported = _customPresets.values.filter { idAndPreset ->
                val parsed = _parsedPresets[idAndPreset.id]
                parsed?.sourceFile != null || !parsed?.rawMilkContent.isNullOrBlank()
            }
            if (imported.isNotEmpty()) {
                imported
            } else if (_customPresets.isNotEmpty()) {
                _customPresets.values.toList()
            } else {
                _presets.filter { it.category == VisualizerCategory.OBSIDIAN_MILKDROP }
            }
        }
    }

    fun generateRandomMilkdropPreset(excludeId: Int? = null): VisualizerPreset {
        val rawPool = getImportedMilkdropPresets()
        val healthyPool = rawPool.filter { preset ->
            val parsed = getParsedPresetFast(preset.id)
            !MilkdropFailedPresetStore.isFailedInMemory(parsed?.sourceFile)
        }
        val milkPool = if (healthyPool.isNotEmpty()) healthyPool else rawPool
        if (milkPool.isNotEmpty()) {
            val candidates = if (excludeId != null && milkPool.size > 1) {
                milkPool.filter { it.id != excludeId }
            } else {
                milkPool
            }
            return candidates.randomOrNull() ?: milkPool.randomOrNull() ?: createDefaultFallback()
        }
        return generateRandomPreset(preferImportedMilkdrop = false, excludeId = excludeId)
    }

    fun getNextMilkdropPreset(currentId: Int): VisualizerPreset {
        val rawPool = getImportedMilkdropPresets()
        val healthyPool = rawPool.filter { preset ->
            val parsed = getParsedPresetFast(preset.id)
            !MilkdropFailedPresetStore.isFailedInMemory(parsed?.sourceFile)
        }
        val milkPool = if (healthyPool.isNotEmpty()) healthyPool else rawPool
        if (milkPool.isNotEmpty()) {
            val idx = milkPool.indexOfFirst { it.id == currentId }
            return if (idx >= 0) {
                milkPool[(idx + 1) % milkPool.size]
            } else {
                milkPool.firstOrNull() ?: createDefaultFallback()
            }
        }
        val all = presets
        if (all.isEmpty()) return createDefaultFallback()
        val idx = all.indexOfFirst { it.id == currentId }
        return if (idx >= 0) all[(idx + 1) % all.size] else (all.firstOrNull() ?: createDefaultFallback())
    }

    fun clearCustomPresets() {
        synchronized(presetsLock) {
            Log.d("VisualizerLibrary", "Clearing ${_customPresets.size} custom presets")
            _customPresets.clear()
            _parsedPresets.clear()
            updatePresetsState()
        }
    }

    private fun initializePresets() {
        _presets.clear()
        var idCounter = 1

        try {
            for (category in VisualizerCategory.entries) {
                val pCounts = when (category) {
                    VisualizerCategory.MANDELBROT_JULIA_ZOOM -> listOf(32, 48, 64, 80, 96, 120, 140, 160, 200, 240)
                    VisualizerCategory.DNA_HELIX_ROTATION -> listOf(16, 20, 24, 28, 32, 36, 40, 48, 56, 64)
                    VisualizerCategory.WIREFRAME_TERRAIN_FLYOVER -> listOf(12, 16, 20, 24, 28, 32, 36, 40, 44, 48)
                    VisualizerCategory.MOIRE_INTERFERENCE_RINGS -> listOf(20, 28, 36, 44, 52, 60, 72, 84, 96, 110)
                    VisualizerCategory.LIQUID_CHROME_MORPH -> listOf(4, 5, 6, 7, 8, 9, 10, 12, 14, 16)
                    VisualizerCategory.BEAT_FIREWORKS_BURST -> listOf(24, 36, 48, 60, 72, 84, 96, 120, 150, 180)
                    VisualizerCategory.CELLULAR_AUTOMATON_LIFE -> listOf(16, 20, 24, 28, 32, 36, 40, 44, 48, 52)
                    VisualizerCategory.CIRCUIT_BOARD_PULSE -> listOf(12, 16, 20, 24, 28, 32, 38, 44, 50, 60)
                    VisualizerCategory.SOLAR_FLARE_PLASMA -> listOf(8, 12, 16, 20, 24, 28, 32, 36, 42, 48)
                    VisualizerCategory.STAINED_GLASS_SHATTER -> listOf(12, 16, 20, 24, 28, 32, 38, 44, 50, 60)
                    VisualizerCategory.WORMHOLE_PORTAL_RING -> listOf(10, 14, 18, 22, 26, 30, 36, 42, 48, 54)
                    VisualizerCategory.NEURAL_NETWORK_PULSE -> listOf(16, 20, 24, 28, 32, 38, 44, 50, 56, 64)
                    VisualizerCategory.INK_DROP_DIFFUSION -> listOf(4, 6, 8, 10, 12, 14, 16, 18, 20, 24)
                    VisualizerCategory.VIBRATING_STRING_HARMONICS -> listOf(3, 4, 5, 6, 7, 8, 9, 10, 12, 14)
                    VisualizerCategory.ORIGAMI_GEOMETRIC_UNFOLD -> listOf(6, 8, 10, 12, 14, 16, 18, 20, 24, 28)
                    VisualizerCategory.SUPERNOVA_RADIAL_BURST -> listOf(16, 24, 32, 40, 48, 60, 72, 84, 96, 120)
                    else -> listOf(6, 10, 16, 24, 32, 40, 48, 56, 64, 20)
                }
                val glows = listOf(0.3f, 0.5f, 0.7f, 0.9f, 1.0f, 1.2f, 1.4f, 1.6f, 1.8f, 2.0f)

                for (i in 0 until 10) {
                    try {
                        val customName = when (category) {
                            VisualizerCategory.OBSIDIAN_MILKDROP -> {
                                val mdPresets = MilkdropPresetLibrary.presets
                                mdPresets[i % mdPresets.size].name
                            }
                            VisualizerCategory.MANDELBROT_JULIA_ZOOM -> listOf("Seahorse Valley Morph", "Julia Dendrite Fractal", "Electric Mandelbrot Core", "Cosmic Spiral Julia", "Deep Orbit Zoom", "Hyperbolic Escape Basin", "Burning Ship Variant", "Feigenbaum Cascade", "Cubic Julia Swirl", "Quantum Multibrot Matrix")[i]
                            VisualizerCategory.DNA_HELIX_ROTATION -> listOf("Double Helix Classic", "Triple Strand Chromosome", "Major Groove Glow", "Base-Pair Ladder Pulse", "Telomere Fluorescence", "Nucleotide Ribbon", "Supercoiled DNA", "RNA Transcription Loop", "Optogenetic Strand", "B-DNA Quantum Lattice")[i]
                            VisualizerCategory.WIREFRAME_TERRAIN_FLYOVER -> listOf("Synthwave Neon Grid", "Cyber Canyon Flight", "Alpine Audio Peaks", "Matrix Trench Run", "Quantum Valley Wireframe", "Sunset Mesh Ridge", "Digital Highlands", "Tron Grid Low-Altitude", "Hyper-Tessellated Range", "Vaporwave Horizon")[i]
                            VisualizerCategory.MOIRE_INTERFERENCE_RINGS -> listOf("Dual Origin Fringes", "Tri-Focal Wavefronts", "Dynamic Phase Moiré", "Hyperbolic Interference", "Optic Chiasm Rings", "Diffraction Lattice", "Stroboscopic Vortices", "Acoustic Beat Fringes", "Concentric Drift Waves", "Quantum Superposition Rings")[i]
                            VisualizerCategory.LIQUID_CHROME_MORPH -> listOf("Mercury Droplets", "Molten Chrome Sphere", "Ferrofluid Spikes", "Iridescent Bismuth Blobs", "Liquid Platinum Core", "Viscous Silver Mesh", "Plasma Liquid Metal", "Superfluid Helium Drops", "Gallic Alloy Morph", "Quicksilver Surge")[i]
                            VisualizerCategory.BEAT_FIREWORKS_BURST -> listOf("Midnight Peony Shells", "Strobe Chrysanthemum", "Willow Golden Cascades", "Crossette Sparkle Star", "Kamuro Heavy Gold", "Palm Tree Radial Burst", "Glittering Dahlia Ring", "Salute Transients", "Brocade Crown Trails", "Multi-Break Grand Finale")[i]
                            VisualizerCategory.CELLULAR_AUTOMATON_LIFE -> listOf("Gosper Glider Gun", "Pulsar Oscillator", "Beacon Rhythm Grid", "Blinker Audio Matrix", "Spaceship Fleet", "Toad Harmonic Colony", "Pentadecathlon Resonator", "Acorn Entropy Growth", "Diehard Life Cycle", "Conway Audio Synthesis")[i]
                            VisualizerCategory.CIRCUIT_BOARD_PULSE -> listOf("Motherboard Bus Transits", "GPU Trace Highway", "Quantum Processor Lattice", "Fiber-Optic Interconnect", "Logic Gate Neon Paths", "Superconductor Grid", "Neural Silicon Bus", "Nanobot Circuit Matrix", "Bioluminescent PCB", "High-Voltage Backplane")[i]
                            VisualizerCategory.SOLAR_FLARE_PLASMA -> listOf("Coronal Mass Ejection", "Chromosphere Turbulence", "Prominence Loop Arc", "Photosphere Sunspots", "Solar Wind Flare", "Magnetic Reconnection", "Thermonuclear Core", "Heliospheric Aurora", "Solar Dynamo Filament", "Superflare Gamma Pulse")[i]
                            VisualizerCategory.STAINED_GLASS_SHATTER -> listOf("Cathedral Rose Window", "Gothic Prism Facets", "Shattered Crystal Mosaic", "Art Nouveau Floral Glass", "Kaleido Stained Panel", "Cobalt Cathedral Glass", "Obsidian Leaded Shards", "Iridescent Tiffany Panes", "Stained Quartz Geometry", "Prismatic Sacred Glass")[i]
                            VisualizerCategory.WORMHOLE_PORTAL_RING -> listOf("Einstein-Rosen Bridge", "Event Horizon Swirl", "Singularity Accretion Ring", "Interstellar Warp Gate", "Tachyon Ring Portal", "Subspace Tunnel Mouth", "Gravitational Lens Vortex", "Chronos Temporal Ring", "Stargate Chevron Horizon", "Dark Energy Funnel")[i]
                            VisualizerCategory.NEURAL_NETWORK_PULSE -> listOf("Deep Synaptic Layers", "Dendrite Impulse Network", "Cortical Column Spike", "Neuroplasticity Flow", "Axon Myelin Glow", "Hebbian Learning Paths", "Transformer Attention Map", "Cognitive Pulse Mesh", "Quantum Neural Mesh", "Bio-Electric Brainwave")[i]
                            VisualizerCategory.INK_DROP_DIFFUSION -> listOf("Sumi-e Charcoal Cloud", "Marbled Indigo Bloom", "Crimson Water Blossom", "Vibrant Alcohol Ink", "Turbulent Watercolor Swirl", "Diffusing Pigment Rings", "Ebony Smoke Plume", "Cyan Aquamarine Drift", "Fluid Marbling Swirls", "Chromatography Dispersion")[i]
                            VisualizerCategory.VIBRATING_STRING_HARMONICS -> listOf("Harp Acoustic Wave", "Bass Guitar Resonator", "Violin Fundamental Mode", "Koto Standing Harmonics", "Electric Cello Wave", "Multi-String Polyphony", "Sitar Sympathetic Resonance", "Double Bass Pluck", "Strobotune Waveform", "Quantum String Theory")[i]
                            VisualizerCategory.ORIGAMI_GEOMETRIC_UNFOLD -> listOf("Miura-Ori Kinetic Fold", "Paper Crane Wingspan", "Yoshizawa Polyhedron", "Waterbomb Tessellation", "Pleated Hexagon Unfold", "Modular Origami Cube", "Crease Pattern Pulse", "Kinetic Paper Bloom", "Fractal Origami Lotus", "Tessellated Flap Grid")[i]
                            VisualizerCategory.SUPERNOVA_RADIAL_BURST -> listOf("Type Ia Relativistic Burst", "Core-Collapse Nebula", "Magnetar Gamma Ray Flash", "Crab Nebula Filament Shock", "Hypernova Plasma Ring", "Pulsar Wind Shockwave", "Stellar Remnant Cloud", "Shock Front Expander", "Cosmic Ray Explosion", "Omega Burst Annihilation")[i]
                            else -> "${category.displayName} ${i + 1}"
                        }
                        val pColor = palette[(i * 3 + category.ordinal) % palette.size]
                        val sColor = palette[(i * 3 + category.ordinal + 5) % palette.size]

                        val assignedId = if (category == VisualizerCategory.OBSIDIAN_MILKDROP) {
                            val md = MilkdropPresetLibrary.presets
                            md.getOrNull(i % md.size)?.id ?: idCounter++
                        } else {
                            idCounter++
                        }

                        _presets.add(VisualizerPreset(
                            id = assignedId,
                            name = customName,
                            category = category,
                            description = "${category.displayName} - $customName visualizer preset.",
                            primaryColor = pColor,
                            secondaryColor = sColor,
                            particleCount = pCounts[i],
                            motionSpeed = 0.5f + (i * 0.14f),
                            sensitivity = 0.8f + (i * 0.12f),
                            beatResponse = 0.85f + (i * 0.15f),
                            glowIntensity = glows[i],
                            geometryMode = GeometryMode.entries[i % GeometryMode.entries.size],
                            symmetryMode = SymmetryMode.entries[i % SymmetryMode.entries.size]
                        ))
                    } catch (e: Throwable) {
                        Log.e("VisualizerLibrary", "Failed to create preset for $category index $i: ${e.message}")
                    }
                }
            }

            if (_presets.isEmpty()) {
                Log.e("VisualizerLibrary", "Presets list is empty after initialization!")
                createFallbackPreset()
            }
            updatePresetsState()
        } catch (e: Throwable) {
            Log.e("VisualizerLibrary", "Critical error during preset initialization: ${e.message}")
            createFallbackPreset()
            updatePresetsState()
        }
    }

    private fun createFallbackPreset() {
        try {
            _presets.clear()
            _presets.add(VisualizerPreset(
                id = 1,
                name = "Default Spectrum",
                category = VisualizerCategory.SPECTRUM_BARS,
                description = "Fallback spectrum bars visualizer",
                primaryColor = Color(0xFF1DB954),
                secondaryColor = Color(0xFFFFD700),
                particleCount = 64,
                motionSpeed = 1.0f,
                sensitivity = 1.0f,
                beatResponse = 1.0f,
                glowIntensity = 1.0f,
                geometryMode = GeometryMode.entries.firstOrNull() ?: GeometryMode.DEFAULT,
                symmetryMode = SymmetryMode.entries.firstOrNull() ?: SymmetryMode.NONE
            ))
            Log.d("VisualizerLibrary", "Created fallback preset")
        } catch (e: Throwable) {
            Log.e("VisualizerLibrary", "Failed to create fallback preset: ${e.message}")
        }
    }

    private fun createDefaultFallback(): VisualizerPreset {
        return VisualizerPreset(
            id = 1,
            name = "Default Fallback",
            category = VisualizerCategory.SPECTRUM_BARS,
            description = "System fallback visualizer",
            primaryColor = Color(0xFF1DB954),
            secondaryColor = Color(0xFFFFD700),
            particleCount = 64,
            motionSpeed = 1.0f,
            sensitivity = 1.0f,
            beatResponse = 1.0f,
            glowIntensity = 1.0f,
            geometryMode = GeometryMode.entries.firstOrNull() ?: GeometryMode.DEFAULT,
            symmetryMode = SymmetryMode.entries.firstOrNull() ?: SymmetryMode.NONE
        )
    }

    fun getPresetById(id: Int): VisualizerPreset {
        return try {
            when (id) {
                1001 -> return VisualizerPreset(1001, "Spectrum Bars", VisualizerCategory.SPECTRUM_BARS, "Clean audio spectrum bars", Color(0xFFE040FB), Color(0xFF00E5FF))
                1002 -> return VisualizerPreset(1002, "Waveform Flow", VisualizerCategory.WAVEFORMS_CURVES, "Oscilloscope flowing soundwave", Color(0xFF00E676), Color(0xFF1DE9B6))
                1003 -> return VisualizerPreset(1003, "Circular Pulse", VisualizerCategory.CIRCULAR_RADIAL, "Radial concentric audio pulse", Color(0xFF00E5FF), Color(0xFFFF4081))
                1004 -> return VisualizerPreset(1004, "Particle Burst", VisualizerCategory.PARTICLES_CONSTELLATIONS, "Dynamic orbital particle explosion", Color(0xFFFFD700), Color(0xFFFF5722))
                1005 -> return VisualizerPreset(1005, "Neon Grid", VisualizerCategory.RETRO_NEON, "Cyberpunk neon perspective grid", Color(0xFFFF0055), Color(0xFF00FFEE))
                1006 -> return VisualizerPreset(1006, "Audio Spectrum", VisualizerCategory.SPECTRUM_BARS, "High-density multi-color EQ spectrum", Color(0xFF7C4DFF), Color(0xFFFF5252))
            }

            synchronized(presetsLock) {
                val customPreset = _customPresets[id]
                if (customPreset != null) {
                    return customPreset
                }
                val parsed = _parsedPresets[id]
                if (parsed != null) {
                    val p = VisualizerPreset(
                        id = parsed.preset.id,
                        name = parsed.name,
                        category = VisualizerCategory.OBSIDIAN_MILKDROP,
                        description = if (parsed.description.isNotEmpty()) "${parsed.description} (${parsed.author})" else "Custom preset by ${parsed.author}",
                        primaryColor = parsed.preset.primaryColor,
                        secondaryColor = parsed.preset.secondaryColor,
                        accentColor = parsed.preset.accentColor
                    )
                    _customPresets[id] = p
                    return p
                }
            }

            val libCustom = MilkdropPresetLibrary.customPresets.find { it.id == id } ?: MilkdropPresetLibrary.presets.find { it.id == id }
            if (libCustom != null) {
                val p = VisualizerPreset(
                    id = libCustom.id,
                    name = libCustom.name,
                    category = VisualizerCategory.OBSIDIAN_MILKDROP,
                    description = if (libCustom.description.isNotEmpty()) "${libCustom.description} (${libCustom.author})" else "Preset by ${libCustom.author}",
                    primaryColor = libCustom.primaryColor,
                    secondaryColor = libCustom.secondaryColor,
                    accentColor = libCustom.accentColor
                )
                synchronized(presetsLock) {
                    _customPresets[id] = p
                }
                return p
            }

            val presetList = presets
            if (presetList.isEmpty()) {
                Log.e("VisualizerLibrary", "Presets list is empty in getPresetById!")
                createFallbackPreset()
                presets.firstOrNull() ?: createDefaultFallback()
            } else {
                presetList.find { it.id == id } ?: run {
                    Log.w("VisualizerLibrary", "Preset with id $id not found, returning first preset")
                    presetList.firstOrNull() ?: createDefaultFallback()
                }
            }
        } catch (e: Throwable) {
            Log.e("VisualizerLibrary", "Error in getPresetById: ${e.message}")
            ObsidianCrashLogger.logException(e, "VisualizerLibrary.getPresetById")
            createDefaultFallback()
        }
    }

    fun generateRandomPreset(preferImportedMilkdrop: Boolean = true, excludeId: Int? = null): VisualizerPreset {
        return try {
            if (preferImportedMilkdrop) {
                val importedMilk = getImportedMilkdropPresets()
                if (importedMilk.isNotEmpty()) {
                    val candidates = if (excludeId != null && importedMilk.size > 1) {
                        importedMilk.filter { it.id != excludeId }
                    } else {
                        importedMilk
                    }
                    return candidates.randomOrNull() ?: importedMilk.random()
                }
            }

            val presetList = presets

            if (presetList.isEmpty()) {
                Log.e("VisualizerLibrary", "Presets list is empty! Attempting recovery...")
                presetsInitialized = false
                val retryList = presets

                if (retryList.isEmpty()) {
                    Log.e("VisualizerLibrary", "Recovery failed, all presets empty. Returning fallback.")
                    createDefaultFallback()
                } else {
                    val candidates = if (excludeId != null && retryList.size > 1) retryList.filter { it.id != excludeId } else retryList
                    candidates.randomOrNull() ?: retryList.random()
                }
            } else {
                val candidates = if (excludeId != null && presetList.size > 1) presetList.filter { it.id != excludeId } else presetList
                candidates.randomOrNull() ?: presetList.random()
            }
        } catch (e: NoSuchElementException) {
            Log.e("VisualizerLibrary", "NoSuchElementException in generateRandomPreset: ${e.message}")
            ObsidianCrashLogger.logException(e, "VisualizerLibrary.generateRandomPreset - empty list")
            createDefaultFallback()
        } catch (e: Throwable) {
            Log.e("VisualizerLibrary", "Unexpected error in generateRandomPreset: ${e.message}")
            ObsidianCrashLogger.logException(e, "VisualizerLibrary.generateRandomPreset")
            createDefaultFallback()
        }
    }

    fun generatePresetForEnergy(isHighEnergy: Boolean, excludeId: Int? = null): VisualizerPreset {
        return try {
            val importedMilk = getImportedMilkdropPresets()
            if (importedMilk.isNotEmpty()) {
                val highEnergyKeywords = listOf(
                    "tokamak", "lasershow", "explosive", "crusher", "vortex", "fire", "acid",
                    "supernova", "adrenaline", "overload", "mashup", "surge", "waaa", "chaos",
                    "hyperdrive", "pulsar", "lightning", "burn", "satanic", "ultramix"
                )
                val energyMatched = importedMilk.filter { preset ->
                    val lower = "${preset.name} ${preset.description}".lowercase()
                    val isHighPreset = highEnergyKeywords.any { lower.contains(it) }
                    if (isHighEnergy) isHighPreset else !isHighPreset
                }.let { pool ->
                    if (excludeId != null && pool.size > 1) pool.filter { it.id != excludeId } else pool
                }
                if (energyMatched.isNotEmpty()) {
                    return energyMatched.random()
                }
                val fallbackMilk = if (excludeId != null && importedMilk.size > 1) {
                    importedMilk.filter { it.id != excludeId }
                } else {
                    importedMilk
                }
                return fallbackMilk.randomOrNull() ?: importedMilk.random()
            }

            val presetList = presets

            if (presetList.isEmpty()) {
                Log.w("VisualizerLibrary", "Presets empty, returning random instead")
                return generateRandomPreset(excludeId = excludeId)
            }

            val highEnergyCategories = setOf(
                VisualizerCategory.OBSIDIAN_MILKDROP,
                VisualizerCategory.RETRO_NEON,
                VisualizerCategory.BEAT_FIREWORKS_BURST,
                VisualizerCategory.BEAT_FLASH_BLOOM,
                VisualizerCategory.ELECTRIC_TESLA_LIGHTNING,
                VisualizerCategory.SUPERNOVA_RADIAL_BURST,
                VisualizerCategory.DIGITAL_MATRIX,
                VisualizerCategory.LIQUID_CHROME_MORPH
            )
            val lowEnergyCategories = setOf(
                VisualizerCategory.OBSIDIAN_MILKDROP,
                VisualizerCategory.MINIMAL_AMBIENT,
                VisualizerCategory.WATER_SURFACE_RIPPLE,
                VisualizerCategory.AURORA_PLASMA_CURTAINS,
                VisualizerCategory.COSMIC_NEBULA,
                VisualizerCategory.INK_DROP_DIFFUSION,
                VisualizerCategory.MANDELBROT_JULIA_ZOOM,
                VisualizerCategory.OBSIDIAN_FLUID
            )

            val targetCategories = if (isHighEnergy) highEnergyCategories else lowEnergyCategories

            val filtered = presetList.filter { it.category in targetCategories && (excludeId == null || it.id != excludeId) }
            if (filtered.isNotEmpty()) {
                filtered.random()
            } else {
                Log.w("VisualizerLibrary", "No presets found for ${if (isHighEnergy) "high" else "low"} energy, using random")
                generateRandomPreset(excludeId = excludeId)
            }
        } catch (e: Throwable) {
            Log.e("VisualizerLibrary", "Error in generatePresetForEnergy: ${e.message}")
            generateRandomPreset(excludeId = excludeId)
        }
    }
}
