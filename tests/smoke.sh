#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
src=app/src/main/java/com/venkras/dialerpatch
javac -encoding UTF-8 -d "$tmp" "$src"/{WavFile,WaveClip,LibraryArchive,FileOperations,PadCommandQueue,PadPlayback,PadProtocol,ReleaseVersion,RestoreLocal,RestoreFiles,RestoreJournal}.java tests/Smoke.java tests/RestoreSmoke.java tests/ProtocolSmoke.java tests/PlaybackSmoke.java
java -ea -cp "$tmp" com.venkras.dialerpatch.Smoke "$tmp"
