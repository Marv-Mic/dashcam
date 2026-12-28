package mt.marvin.dashcam

/** Camera settings shown in the app (Viofo A329S command ids; labels from the VIOFO app's own option lists). */
object Settings {
    class Setting(val cmd: Int, val name: String, val options: List<Pair<Int, String>>)
    class Group(val name: String, val items: List<Setting>)

    /** Settings the camera only accepts while it isn't recording. */
    val RECORD_GATED = setOf(2003, 8200)

    val groups = listOf(
        Group("Impacts and parking", listOf(
            Setting(2011, "Impact sensitivity while driving", listOf(0 to "Off", 1 to "Low", 2 to "Medium", 3 to "High")),
            Setting(8204, "Impact sensitivity when parked", listOf(1 to "Low", 2 to "Medium", 3 to "High")),
            Setting(9349, "Impact alert after parking", listOf(0 to "Off", 1 to "On")),
            Setting(8205, "Parking mode", listOf(0 to "Off", 1 to "Hybrid (record, then impact only)", 2 to "Low-power impact only", 3 to "Time lapse 1fps (SNV)", 4 to "Time lapse 1 fps", 5 to "Time lapse 2 fps", 6 to "Time lapse 3 fps", 7 to "Time lapse 5 fps", 8 to "Time lapse 10 fps", 9 to "Low Bitrate Recording", 10 to "Auto Event Detection")),
            Setting(9341, "Hybrid records with", listOf(0 to "Low bitrate", 1 to "Event detection", 2 to "Time lapse 1fps (SNV)", 3 to "Time lapse 1 fps", 4 to "Time lapse 2 fps", 5 to "Time lapse 3 fps", 6 to "Time lapse 5 fps", 7 to "Time lapse 10 fps")),
            Setting(8207, "Parking motion sensitivity", listOf(0 to "Low", 1 to "Medium", 2 to "High")),
            Setting(8233, "Delay before parking mode", listOf(0 to "Off", 1 to "90sec")),
            Setting(8232, "Parking recording time limit", listOf(0 to "No limit", 1 to "30min", 2 to "1h", 3 to "2h", 4 to "3h", 5 to "4h", 6 to "6h", 7 to "8h", 8 to "12h", 9 to "24h", 10 to "48h")),
            Setting(9343, "Battery protection cut-off", listOf(0 to "Off", 1 to "12.4V/24.8V", 2 to "12.2V/24.4V", 3 to "12.0V/24.0V")),
            Setting(9351, "Back up parking impact clips", listOf(0 to "Off", 1 to "On")),
            Setting(9225, "GPS when parked", listOf(0 to "Off", 1 to "On")),
            Setting(9320, "HDR when parked", listOf(0 to "Off", 1 to "On")),
            Setting(9226, "Front light when parked", listOf(0 to "All off", 1 to "All on", 2 to "Power light only")),
            Setting(9337, "Rear light when parked", listOf(0 to "Off", 1 to "On")),
        )),
        Group("Recording", listOf(
            Setting(2003, "Clip length", listOf(1 to "1min", 2 to "2min", 3 to "3min", 4 to "5min", 5 to "10min")),
            Setting(8200, "Video quality (bitrate)", listOf(0 to "Low", 1 to "Normal", 2 to "High", 3 to "Maximum")),
            Setting(2007, "Microphone", listOf(0 to "Off", 1 to "On")),
            Setting(9318, "Front HDR", listOf(0 to "Off", 1 to "On", 2 to "Auto")),
            Setting(9319, "Rear HDR", listOf(0 to "Off", 1 to "On", 2 to "Auto")),
            Setting(8206, "Time-lapse while driving", listOf(0 to "Off", 1 to "Time lapse 1 fps", 2 to "Time lapse 2 fps", 3 to "Time lapse 3 fps", 4 to "Time lapse 5 fps", 5 to "Time lapse 10 fps")),
            Setting(8215, "Light flicker frequency", listOf(0 to "50Hz", 1 to "60Hz")),
            Setting(9220, "Mirror rear image", listOf(0 to "Off", 1 to "On")),
            Setting(8224, "Rotate front image", listOf(0 to "Off", 1 to "On")),
            Setting(8226, "Rotate rear image", listOf(0 to "Off", 1 to "On")),
            Setting(9330, "Privacy mode", listOf(0 to "Off", 1 to "On")),
            Setting(9347, "Rear camera", listOf(0 to "Off", 1 to "On", 2 to "Only while driving", 3 to "Only when parked")),
            Setting(9342, "Join front and rear into one video", listOf(0 to "Off", 2 to "Front + rear")),
        )),
        Group("Text on the video", listOf(
            Setting(2008, "Date and time", listOf(0 to "Off", 1 to "On")),
            Setting(8210, "GPS speed and position", listOf(0 to "Off", 1 to "Speed + Coordinates", 2 to "Speed", 3 to "Coordinates")),
            Setting(8213, "Camera model", listOf(0 to "Off", 1 to "On")),
            Setting(9348, "Car battery voltage", listOf(0 to "Off", 1 to "On")),
            Setting(9229, "VIOFO logo", listOf(0 to "Off", 1 to "On")),
            Setting(9311, "HDR label", listOf(0 to "Off", 1 to "On")),
            Setting(9230, "Custom text", listOf(0 to "Off", 1 to "On")),
            Setting(9231, "Number plate", listOf(0 to "Off", 1 to "On")),
            Setting(9331, "Text colour", listOf(0 to "White", 1 to "Yellow", 2 to "Cyan", 3 to "Golden")),
        )),
        Group("GPS, time and units", listOf(
            Setting(8208, "GPS", listOf(0 to "Off", 1 to "On")),
            Setting(8209, "Speed unit", listOf(0 to "MPH", 1 to "Km/h")),
            Setting(8212, "Time zone", listOf(0 to "GMT+0", 1 to "GMT+1", 2 to "GMT+2", 3 to "GMT+3", 4 to "GMT+3:30", 5 to "GMT+4", 6 to "GMT+4:30", 7 to "GMT+5", 8 to "GMT+5:30", 9 to "GMT+6", 10 to "GMT+6:30", 11 to "GMT+7", 12 to "GMT+8", 13 to "GMT+9", 14 to "GMT+9:30", 15 to "GMT+10", 16 to "GMT+10:30", 17 to "GMT+11", 18 to "GMT+12", 19 to "GMT+13", 20 to "GMT-1", 21 to "GMT-2", 22 to "GMT-2:30", 23 to "GMT-3", 24 to "GMT-3:30", 25 to "GMT-4", 26 to "GMT-5", 27 to "GMT-6", 28 to "GMT-7", 29 to "GMT-8", 30 to "GMT-9", 31 to "GMT-10", 32 to "GMT-11", 33 to "GMT-12")),
            Setting(9323, "Daylight saving time", listOf(0 to "Off", 1 to "On")),
            Setting(9321, "Clock format", listOf(0 to "24h", 1 to "12h")),
            Setting(8211, "Date format", listOf(0 to "YY-MM-DD", 1 to "MM-DD-YY", 2 to "DD-MM-YY")),
        )),
        Group("Sounds, lights and screen", listOf(
            Setting(9221, "Voice announcements", listOf(0 to "Off", 1 to "On", 2 to "Only Critical Alerts")),
            Setting(8053, "Volume", listOf(0 to "Low", 1 to "Medium", 2 to "High")),
            Setting(8214, "Beeps", listOf(0 to "Off", 1 to "Button Beep Only", 2 to "Startup Sound Only", 3 to "All on")),
            Setting(8250, "Screen turns off after", listOf(2 to "3sec", 3 to "15sec", 4 to "30sec", 5 to "1 min", 6 to "3 min")),
            Setting(9224, "Front status light", listOf(0 to "All off", 1 to "All on", 2 to "Power light only")),
            Setting(9329, "Rear status light", listOf(0 to "Off", 1 to "On")),
            Setting(8223, "Start recording delay", listOf(0 to "Off", 1 to "5sec", 2 to "10sec")),
            Setting(9312, "Remind me to format the card", listOf(0 to "Off", 1 to "15 days", 2 to "30 days", 3 to "60 days")),
            Setting(9227, "Voice control", listOf(0 to "Off", 1 to "On")),
        )),
        Group("Bluetooth remote button", listOf(
            Setting(9314, "Single press", listOf(0 to "Microphone on/off", 1 to "Take a photo", 2 to "Wi-Fi on/off", 3 to "Power off", 4 to "Time-lapse recording", 5 to "HDR on/off", 6 to "Parking mode", 7 to "Rear camera on/off")),
            Setting(9313, "Other press", listOf(0 to "Microphone on/off", 1 to "Take a photo", 2 to "Wi-Fi on/off", 3 to "Power off", 4 to "Time-lapse recording", 5 to "HDR on/off", 6 to "Parking mode", 7 to "Rear camera on/off")),
        )),
    )

    /** Values the camera reports that aren't settings (status, read-only or unknown). Listed only in the test report. */
    val NOT_SETTINGS = setOf(2001, 2016, 8202, 8222, 8220, 8201, 3008, 3009, 3028, 9315, 9340, 9352,
        // Older duplicates of settings above, or ones for the interior camera you don't have.
        2002, 2004, 2005, 2006, 8203, 8225, 9219, 9322, 9333, 9336, 9338, 9339)
}
