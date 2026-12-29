#!/bin/bash
# Works out walking distances between stops. Run after network.bin or walk.bin changes. Needs kotlinc and java.
set -e
cd "$(dirname "$0")/.."
kotlinc app/src/main/java/com/splashmurray/bangkoktransit/core/*.kt tools/MakeTransfers.kt -include-runtime -d /tmp/transfers.jar
java -Xmx3g -jar /tmp/transfers.jar app/src/main/assets
