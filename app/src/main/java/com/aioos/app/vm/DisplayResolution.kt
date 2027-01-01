package com.aioos.app.vm

enum class DisplayResolution(
    val label: String,
    val width: Int,
    val height: Int
) {
    AUTO("Auto (1280×720)", 1280, 720),
    RES_800x600("800×600 (4:3)", 800, 600),
    RES_1024x768("1024×768 (4:3)", 1024, 768),
    RES_1280x720("1280×720 (HD)", 1280, 720),
    RES_1600x900("1600×900 (HD+)", 1600, 900),
    RES_1920x1080("1920×1080 (FHD)", 1920, 1080)
}

enum class DisplayScaleMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    STRETCH("Stretch")
}
