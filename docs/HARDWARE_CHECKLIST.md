# Hardware verification

- [ ] Grant or deny Nearby devices permission on Android 12+; scan with Location enabled on Android 8–11.
- [ ] Find a device advertising as `Bruc` without a service UUID; connect only to the selected device.
- [ ] Confirm notifications and command writes on the custom serial service and, where available, Nordic UART.
- [ ] Confirm a first frame, correct dimensions and colors, and redraws after button presses.
- [ ] Check each D-pad button, Back, and long presses.
- [ ] Check Back and the display remain visible together in portrait and landscape.
- [ ] Rotate the phone without breaking the connection.
- [ ] Leave the Remote tab or background the app and confirm that streaming pauses; return and confirm it resumes.
- [ ] Verify `info`, `free`, `uptime`, and `date` produce readable output.
- [ ] Save a PNG; verify that canceling the chooser leaves no file.
- [ ] Disable Bluetooth or reboot Bruce; confirm the UI shows the disconnect and can reconnect after re-enabling BLE API.
- [ ] Confirm Refresh redraws without rebooting Bruce, and power commands require confirmation.

For a compatibility report, include the phone, Android version, board, firmware version, GATT service, and observed behavior.
