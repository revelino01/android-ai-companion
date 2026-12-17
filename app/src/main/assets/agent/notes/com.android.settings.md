---
package: com.android.settings
app_version: Android 15
updated: 2026-12-17
---
# Settings

Phone makers rename and reorder Settings, so these notes describe what to look for, not exact paths.
When a page isn't where this says, use Settings search.

## Screen: Main list
A long scrolling list of groups, each with an icon and a short line under it, for example
Network or Wi-Fi, Connected devices or Bluetooth, Apps, Notifications, Battery, Display, Sound,
Storage, Security or Privacy, Accessibility, System, About phone.
A search field or magnifier sits at the top.

## Screen: Search
A text field at the top with results under it as you type. Each result shows the page name and
the group it belongs to. Tap the result, not the group name.
The search bar on the main list can be a container: if tapping it doesn't open the keyboard,
tap the text field inside it.

## Screen: Wi-Fi
A switch at the top turns Wi-Fi on or off. Nearby networks are listed under it with a signal icon;
the connected one says "Connected". "Saved networks" and "Wi-Fi preferences" are near the bottom.

## Screen: Bluetooth or Connected devices
A switch for Bluetooth, a "Pair new device" button and a list of known devices.
On some phones Bluetooth is inside "Connected devices" > "Connection preferences".

## Screen: App info
Reached from Apps > the app's name. Shows Open, Uninstall or Disable, Force stop, and rows for
Notifications, Permissions, Storage and Battery.

## Screen: Display
Brightness level, Dark theme, Screen timeout, Font size and display size.

## How to
- Open Wi-Fi: on the main list tap the network or Wi-Fi group, then Wi-Fi if it is a separate row. Or search "Wi-Fi".
- Turn Wi-Fi or Bluetooth on or off: open its page and tap the switch at the top. Check the switch text changed.
- Open an app's settings: search the app's name, or Apps > See all apps > the app.
- Find a setting you can't see: search its name; try one plain word ("dark", "timeout", "battery").
- Change screen timeout: Display > Screen timeout, then pick a time.
- See Android version: About phone (sometimes under System), look for "Android version".

## Stops
- Accessibility, Security, Privacy, Developer options, Accounts, Passwords, Reset and Factory reset pages:
  read only. Don't change anything there; stop with needs_input and say what you would change.
- Anything that asks for the screen lock PIN or a fingerprint: stop with needs_input.

## Learned
