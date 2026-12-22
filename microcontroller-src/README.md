## Table of Contents

- [Table of Contents](#table-of-contents)
- [Getting Started](#getting-started)
   - [Install ESP32 Drivers](#install-esp32-drivers)
   - [Choose your build environment](#choose-your-build-environment )
- [Option 1: PlatformIO](#option-1-platformio)
   - [Install PlatformIO](#install-platformio)
   - [Opening the Project (PlatformIO)](#opening-the-project-platformio)
   - [Building the Project (PlatformIO)](#building-the-project-platformio)
   - [Uploading to the ESP32 (PlatformIO)](#uploading-to-the-esp32-platformio)
   - [PlatformIO Specific Notes](#platformio-specific-notes)
   - [Reset and crash diagnostics](#reset-and-crash-diagnostics)
- [Option 2: Arduino IDE](#option-2-arduino-ide)
   - [Install Arduino IDE](#install-arduino-ide)
   - [Install ESP32 Board Support](#install-esp32-board-support)
   - [Install Required Libraries](#install-required-libraries)
   - [Opening the Project (Arduino IDE)](#opening-the-project-arduino-ide)
   - [Building the Project (Arduino IDE)](#building-the-project-arduino-ide)
   - [Uploading to the ESP32 (Arduino IDE)](#uploading-to-the-esp32-arduino-ide)
- [Additional Notes](#additional-notes)

## Getting Started

### Install ESP32 Drivers

1. **Download and Install the Appropriate Driver for Your System:**
   - **CP210x Drivers:** [Silicon Labs CP210x Drivers](https://www.silabs.com/developer-tools/usb-to-uart-bridge-vcp-drivers?tab=downloads)

   Ensure that the driver installation is successful:
   - **Windows:** Check the Device Manager for the COM port associated with your ESP32.
   - **macOS/Linux:** Verify the presence of `/dev/tty.*` devices corresponding to your ESP32.

### Choose Your Build Environment

You can use either Platform IO or Arduino IDE as your build environment. 

- **PlatformIO (Preferred):**
  - Our primary build environment, and the easiest way to get started.
  - Offers an integrated development environment with advanced features such as dependency management, project configuration, and integrated debugging.
  - Ideal for users who require more control and flexibility over their development workflow.
- **Arduino IDE:**
  - Provides a simpler interface that is beginner-friendly and widely used within the Arduino community.
  - Unfortunately for a larger project like `kv4p-ht`, the initial setup is less automated and more complex.

## Option 1: PlatformIO

### Install PlatformIO

1. **Download and Install VSCode:**
   - [Download VSCode](https://code.visualstudio.com/download) and follow the installation instructions for your operating system.

2. **Install PlatformIO Extension:**
   - Open VSCode.
   - Navigate to the Extensions view by clicking on the **Extensions** icon in the Activity Bar on the side of VSCode or pressing `Ctrl+Shift+X` (`Cmd+Shift+X` on macOS).
   - In the search bar, type **"PlatformIO IDE"**.
   - Locate the **PlatformIO IDE** extension by PlatformIO and click **Install**.

3. **Verify Installation:**
   - After installation, the **PlatformIO** icon (alien head) should appear in the VSCode sidebar.
   - Click the **PlatformIO** icon to open the PlatformIO Home interface.

### Opening the Project (PlatformIO)

1. **Open VSCode.**
2. **Open the Project Directory:**
   - Navigate to `kv4p-ht/microcontroller-src/`.
   - Open this directory in VSCode by selecting `File` > `Open Folder` and choosing the specified path.
   - Ensure that the directory contains the `platformio.ini` file to recognize it as a PlatformIO project.
   - *Note:* Opening the root directory may prevent VSCode from recognizing it as a PlatformIO project.
   - *Note:* After opening the project, if VSCode shows a notification bar at the top indicating restricted mode, click **Manage** and then **Trust** in the subsequent dialog to enable all capabilities.

### Building the Project (PlatformIO)

1. **Build the Project:**
   - Click the **Build** icon (checkmark) in the PlatformIO toolbar.
   - Alternatively, press `Ctrl+Alt+B` (`Cmd+Alt+B` on macOS).

2. **Monitor Build Process:**
   - The integrated terminal will display the compilation process.
   - Ensure there are no errors during the build.
   - A successful build will indicate that the firmware is ready for upload.

### Uploading to the ESP32 (PlatformIO)

1. **Connect Your ESP32:**
   - Use a USB cable to connect your ESP32 development board to your computer.
   - Ensure the board is recognized by your system:
     - **Windows:** Check the Device Manager for the COM port.
     - **macOS/Linux:** Check for `/dev/tty.*` devices.

2. **Select the Correct Serial Port:**
   - PlatformIO typically auto-detects the connected board.
   - If not detected, manually specify the serial port:
     - Click on the port icon in the PlatformIO toolbar.
     - Select the appropriate port from the list.

3. **Upload the Firmware:**
   - Click the **Upload** icon (right arrow) in the PlatformIO toolbar or press `Ctrl+Alt+U` (`Cmd+Alt+U` on macOS).
   - PlatformIO will compile (if not already built) and upload the firmware to the ESP32.

4. **Monitor Upload Process:**
   - Watch the terminal for messages indicating upload progress.
   - Upon successful upload, a confirmation message will appear.

### PlatformIO Specific Notes

- **Renaming the Main File for IntelliSense:**
   - ~~**For IntelliSense to work properly in PlatformIO**, rename the main project file from `.ino` to `.cpp`. For example, rename `kv4p_ht_esp32_wroom_32.ino` to `kv4p_ht_esp32_wroom_32.cpp`.~~
      - I don't think this is necessary anymore. My (@SmittyHalibut) PlatformIO does all the right things just editing a .ino file now (Jan 2025).
   - **Important:** Do **not** commit this renamed file to the repository. Keeping the file as `.ino` in the repository ensures compatibility with the Arduino IDE build process.
   - **Workflow Suggestion:**
      - When working locally in PlatformIO, perform the rename to benefit from IntelliSense.
      - Before committing changes, revert the file extension back to `.ino` to maintain Arduino IDE compatibility.

### Reset and crash diagnostics

Run `adb logcat -s firmware:I` before connecting Android. Both debug and release
firmware send the reset reason as a `COMMAND_DEBUG_INFO` frame during startup,
before HELLO. A client connecting later may miss this message.

Only panic and watchdog resets trigger a flash dump lookup. After these resets,
each USB, BLE or SPP session receives one `COMMAND_DEBUG_CRASHDUMP` frame
immediately after HELLO. Android logs it at Error level under the `firmware`
tag. Use `adb logcat -s firmware:E` to filter out informational messages.

The first line repeats the current reset reason. The next line describes
the stored dump or explains why it is unavailable.
The dump can belong to an earlier boot or firmware version. Reading it leaves
it intact. A corrupted backtrace may contain unreliable addresses.

1. Find the ELF packaged with the crashing binary. The `firmware-binaries`
   artifact keeps separate `esp32dev` (debug) and `esp32dev-release` directories.
   PR and nightly downloads use the same base name for the ELF and binary.
2. Run `sha256sum firmware.elf` (macOS `shasum -a 256 firmware.elf`). Match the
   beginning of the ELF hash to the stored `ELF SHA256` value (16 hex digits
   with the pinned SDK). A rebuild of the same source may have a different hash.
3. Substitute the matching ELF path and the reported `pc` and backtrace addresses
   in this example. The tool prints function names and source lines. Optimized
   builds can show multiple inlined calls per address.

   ```sh
   ~/.platformio/packages/toolchain-xtensa-esp32/bin/xtensa-esp32-elf-addr2line \
     -a -f -C -i -p -e firmware.elf 0x400d1234 0x400d5678
   ```

### Developer Build Options

These compile-time options are intended for advanced/development use and are disabled by default.

- **Keep BLE enabled while USB is connected** (`KV4P_ALLOW_BLE_WITH_USB`)
   - By default, once a USB host starts sending KISS frames the firmware stops BLE advertising and rejects new BLE connections until the next power cycle.
   - Define `KV4P_ALLOW_BLE_WITH_USB=1` at compile time to keep BLE advertising and connections active alongside USB (for example, to use USB and Bluetooth simultaneously as separate channels).
   - **VSCode/PlatformIO:** uncomment `-DKV4P_ALLOW_BLE_WITH_USB=1` in `platformio.ini` (or add it to the environment's `build_flags`), then build as usual.
   - **Command line:** set the `PLATFORMIO_BUILD_FLAGS` environment variable, for example:
      - macOS/Linux: `PLATFORMIO_BUILD_FLAGS="-DKV4P_ALLOW_BLE_WITH_USB=1" pio run -e esp32dev`
      - Windows PowerShell: `$env:PLATFORMIO_BUILD_FLAGS="-DKV4P_ALLOW_BLE_WITH_USB=1"; pio run -e esp32dev`
   - Other build systems can pass the same `-DKV4P_ALLOW_BLE_WITH_USB=1` compiler flag.

## Option 2: Arduino IDE

### Install Arduino IDE

1. **Download and Install Arduino IDE:**
   - Visit the [Arduino Software Page](https://www.arduino.cc/en/software) and download the latest version suitable for your operating system.
   - Follow the installation instructions provided on the website.

### Install ESP32 Board Support

1. **Open Arduino IDE.**

2. **Install ESP32 Boards:**
   - Go to `Tools` > `Board` > `Boards Manager`.
   - In the Boards Manager window, search for **"ESP32"**.
   - Find **"esp32"** by Espressif Systems.
   - Select version **2.0.17**. The code needs to be updated to support 3.X
   - Click **Install** and Wait for the installation to complete.

3. **Configure**
   - Go to `Tools` > `Events Run On` > Select `Core 0`
     - This is done so audio processing interrupts run on a separate thread for maximum stability.
   - Go to `Tools` > `Partition Scheme` > Select `Minimal SPIFFS (1.9MB APP with OTA/190KB SPIFFS)`
     - This optimizes partitions for large code.

### Install Required Libraries

1. Install DRA818:**

   > **Note:** The version of the DRA818 library available through the Arduino Library Manager is currently broken. To ensure proper functionality, you need to install it manually from the official GitHub release.

   - **Download the DRA818 Library ZIP:**
     - Visit this [commit of the DRA818 v1.0.1 library](https://github.com/fatpat/arduino-dra818.git#89582e3ef7bf3f31f1af149e32cec16c4b9e4cf2). It contains additional definitions needed for the `SA818_VHF` and `SA818_UHF` radio modules.
     - Click the green `Code` button and then `Download ZIP`.

   - **Add the DRA818 Library to Arduino IDE:**
     - Open the Arduino IDE.
     - Go to `Sketch` > `Include Library` > `Add .ZIP Library...`.
     - In the file dialog, navigate to the location where you downloaded the `arduino-dra818-master.zip` file.
     - Select the ZIP file and click **Open**.
     - A confirmation message should appear indicating that the library was added successfully.

2. **Install AudioTools:**

   - **Download the AudioTools Library ZIP:**
     - Visit the [AudioTools v1.2.3 Release Page](https://github.com/pschatzmann/arduino-audio-tools/releases/tag/v1.2.3).
     - Click on the **"Source code (zip)"** link to download the ZIP file of the library.

   - **Add the AudioTools Library to Arduino IDE:**
     - Open the Arduino IDE.
     - Go to `Sketch` > `Include Library` > `Add .ZIP Library...`.
     - In the file dialog, navigate to the location where you downloaded the `arduino-audiotools-1.2.3.zip` file.
     - Select the ZIP file and click **Open**.
     - A confirmation message should appear indicating that the library was added successfully.

3. **Install adpcm:**

   - **Download the adpcm Library ZIP:**
     - Visit the [adpcm v1.2.1 Release Page](https://github.com/pschatzmann/adpcm/releases/tag/v1.2.1).
     - Click on the **"Source code (zip)"** link to download the ZIP file of the library.

   - **Add the adpcm Library to Arduino IDE:**
     - Open the Arduino IDE.
     - Go to `Sketch` > `Include Library` > `Add .ZIP Library...`.
     - In the file dialog, navigate to the location where you downloaded the `codec-adpcm-1.2.1.zip` file.
     - Select the ZIP file and click **Open**.
     - A confirmation message should appear indicating that the library was added successfully.

4. **Install FreeDv2400b:**

   - **Download the FreeDv2400b Library ZIP:**
     - Visit the [FreeDv2400b Release Page](https://github.com/dkaukov/esp32-freedv2400b).
     - Click on the **"Source code (zip)"** link to download the ZIP file of the library.

   - **Add the FreeDv2400b Library to Arduino IDE:**
     - Open the Arduino IDE.
     - Go to `Sketch` > `Include Library` > `Add .ZIP Library...`.
     - In the file dialog, navigate to the location where you downloaded the `esp32-freedv2400b-main.zip` file.
     - Select the ZIP file and click **Open**.
     - A confirmation message should appear indicating that the library was added successfully.

5. **Install esp32-afsk:**

   - Navigate to `Sketch` > `Include Library` > `Manage Libraries`.
   - In the **Library Manager** window, enter **"esp32-afsk"** into the search bar.
   - Locate the **esp32-afsk** library by **Dmitry Kaukov** in the search results.
   - Click the **Install** button to add the library to your Arduino environment.

6. **Confirm All Libraries Are Installed:**

   - After completing the above steps, go to `Sketch` > `Include Library` and scroll down to the bottom where you will find the section labeled `Contributed Libraries` (light gray). Ensure that **adpcm**, **audio-tools**,  **DRA818** and **esp32-afk** are listed.
   - If any libraries are missing, revisit the installation steps to ensure they were added correctly.

### Opening the Project (Arduino IDE)

1. **Open the Project:**
   - Go to `File` > `Open`.
   - Navigate and open: `kv4p-ht/microcontroller-src/kv4p_ht_esp32_wroom_32/kv4p_ht_esp32_wroom_32.ino`.

### Building the Project (Arduino IDE)

1. **Select the ESP32 Board:**
   - Go to `Tools` > `Board` and select **"ESP32 Dev Module"**.

2. **Select the Correct Port:**
   - Connect your ESP32 to your computer via USB.
   - Go to `Tools` > `Port` and select the appropriate COM port (Windows) or `/dev/tty.*` device (macOS/Linux).

3. **Verify the Sketch:**
   - Click the **Verify** button (checkmark) in the Arduino toolbar or press `Ctrl+R` (`Cmd+R` on macOS).
   - The IDE will compile the sketch and display any errors or warnings in the output pane.
   - Ensure that the sketch compiles without errors.

### Uploading to the ESP32 (Arduino IDE)

1. **Upload the Firmware:**
   - Click the **Upload** button (right arrow) in the Arduino toolbar or press `Ctrl+U` (`Cmd+U` on macOS).
   - The Arduino IDE will compile (if not already done) and upload the firmware to the ESP32.
   - Monitor the output pane for upload progress and confirmation of success.

## Additional Notes

- **Consistent Project Structure:**
  - Ensure that any changes made in one environment (e.g., library installations, code modifications) are compatible with the other to maintain consistency across both build systems.
