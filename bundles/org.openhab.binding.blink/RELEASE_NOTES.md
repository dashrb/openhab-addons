# Release Notes (Newest at bottom)

## Changes in 5.2.0.202601151552

- authentication works again; Blink had modified their authentication method in mid 2025, which broke previous versions of this binding
- motion trigger events are now delivered to the camera’s Motion Triggered channel

## Changes in 5.2.0.202602072213

1. On startup, the most recent motion thumbnail is published to the motion thumbnail channel (even if it's old; this is not a motion event!)
1. Implemented Blink Recorded Clips web page: a swimlane viewer for thumbnails & videos (see screenshot below)
1. Implemented 11 new properties (camera details) & 8 new channels (motion thumbnail, batt voltage, RSSI, etc)

### Camera Detail Properties

1. Firmware Version
1. Power Source (usb or batteries)
1. First Boot date / time
1. Color (black or white)
1. MAC Address (useful for your advanced firewall / DHCP rules)
1. Camera Model (Gen 1 XT, Gen 2 XT2, Gen 3 Catalina, Gen 4 Sedona, White (gen 2 indoor), lotus (doorbell), owl (mini), etc)
1. Last Battery Voltage Check date / time
1. IP Address
1. Date Added to Blink Network (if you delete a camera in Blink, and readd it, this date changes)
1. Network Error Count (cameras with weak wifi or sync module connectivity will show errors here)
1. Serial Number

### New Camera Channels

1. Battery Voltage (a measured voltage number like 1.65v)
1. Motion Thumbnail (the thumbnail of your most recent motion event)
1. Last Communication (Advanced)
1. High Usage Rate (Advanced)
1. WiFi Signal Strength (Advanced)
1. WiFi RSSI (Advanced)
1. Sync Module Signal Strength (Advanced)
1. Sync Module RSSI (Advanced)

### Blink Recorded Video Clips

![driveway camera](doc/driveway.png)

## Changes in 5.2.0.202602242208

1. Added initial support for Sync Module info as part of the Network Thing, including wifi strength advanced channel
1. Fix bug where Camera thing's "Power Source" did not properly reflect use of Batteries
1. Updated README.md with more user documentation

## Changes in 5.3.0.202609290247

1. fix memory leak when setThumbnail is used often (the new thumbnails were cached forever) -- Thanks to Lutz_Kittel for the bug report and analysis!
1. Blink Account login is now more resilient: during all stages of login, treat any 2xx http result codes as success, instead of expecting exactly 200 or 201
1. add cosmetic support for Sync Module XR+ (monte): Network Sync Module Properties now shows XR+ rather than XR? for these devices

## Changes in 5.4.0.202612301943

1. Add channels for doorbell battery voltage & WiFi RSSI values, plus temperature for newer models
1. Also, update RSSI channel values when they change (previously only reflected true data when the channel was initially linked to an Item)
1. Transition homescreen to blink API v4: v1 stopped returning clips newer than 2026-11-14(ish)
1. Blink Recorded Video Clips web page now provides video duration
1. Clean up memory (resource) leak when reading thumbnails (InputStreamResponseListener leak, eventually caused thumbnails to stop loading)
1. Update to openhab 5.3.0 API (jetty 12) using patch by Soren_Rinne
