#!/usr/bin/env bash

OUT="step_debug_bundle.txt"

echo "PedoAndroidDev Step Debug Bundle" > "$OUT"
echo "Generated: $(date)" >> "$OUT"
echo >> "$OUT"

echo "================ GIT =================" >> "$OUT"
git status >> "$OUT" 2>&1
git branch --show-current >> "$OUT" 2>&1
git log -5 --oneline >> "$OUT" 2>&1
echo >> "$OUT"

echo "================ IMPORTANT GREP =================" >> "$OUT"

git grep -n \
-e "TYPE_STEP_COUNTER" \
-e "START_STICKY" \
-e "startForeground" \
-e "NotificationManager" \
-e "notify(" \
-e "onTaskRemoved" \
-e "onDestroy" \
-e "registerListener" \
-e "unregisterListener" \
-e "trackingEnabled" \
-e "STEP_PROCESS" \
-e "STEP_SENSOR" \
-e "STEP_NOTIFICATION" \
-e "STEP_RECOVERY" \
>> "$OUT" 2>&1

echo >> "$OUT"

echo "================ SOURCE FILES =================" >> "$OUT"

find app/src/main -type f \( \
-name "*StepTrackingForegroundService*.kt" -o \
-name "*StepSensorTracker*.kt" -o \
-name "*StepTrackingRepository*.kt" -o \
-name "*StepRepository*.kt" -o \
-name "*StepDao*.kt" -o \
-name "*StepEntity*.kt" -o \
-name "*Database*.kt" -o \
-name "*AppPreferences*.kt" -o \
-name "*DataStore*.kt" -o \
-name "*Recovery*.kt" -o \
-name "*Vehicle*.kt" -o \
-name "*ActivityRecognition*.kt" -o \
-name "*ViewModel*.kt" -o \
-name "App.kt" -o \
-name "AndroidManifest.xml" \
\) -print0 |
while IFS= read -r -d '' FILE
do
    echo >> "$OUT"
    echo "##################################################" >> "$OUT"
    echo "FILE: $FILE" >> "$OUT"
    echo "##################################################" >> "$OUT"
    cat "$FILE" >> "$OUT"
    echo >> "$OUT"
done

echo >> "$OUT"
echo "================ MODULE GRADLE =================" >> "$OUT"

for FILE in app/build.gradle app/build.gradle.kts
do
    if [ -f "$FILE" ]; then
        echo "FILE: $FILE" >> "$OUT"
        cat "$FILE" >> "$OUT"
    fi
done

echo
echo "Created: $OUT"
wc -l "$OUT"
