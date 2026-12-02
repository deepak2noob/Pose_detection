
#!/bin/bash

echo "Starting Gym Buddy..."

cd /f/DEV/repo/Gym-Buddy || exit 1

export JAVA_HOME="/f/New Folder"
export ANDROID_HOME="/g/MobileSdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"

echo "Checking emulator..."
adb devices

echo "Building and installing app..."
./gradlew installDebug --no-configuration-cache || exit 1

echo "Launching Gym Buddy..."
adb shell monkey -p com.example.posebenchmark 1

echo "Gym Buddy launched!"
