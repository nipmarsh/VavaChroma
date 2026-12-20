#!/bin/sh
# Toolbox icon and TV banner (320×180) as vector drawables (no image tool needed): <out-res-dir>
set -eu
OUT=$1
mkdir -p "$OUT/drawable"
rm -f "$OUT/drawable/icon.png" "$OUT/drawable/banner.png"
# A red toolbox: grey handle, darker lid, yellow latch
BOX='    <path android:fillColor="#263238" android:pathData="M8,2h32a6,6 0 0 1 6,6v32a6,6 0 0 1 -6,6h-32a6,6 0 0 1 -6,-6v-32a6,6 0 0 1 6,-6z" />
    <path android:strokeColor="#B0BEC5" android:strokeWidth="3" android:fillColor="#00000000" android:pathData="M17,15V10.5a2.5,2.5 0 0 1 2.5,-2.5h9a2.5,2.5 0 0 1 2.5,2.5V15" />
    <path android:fillColor="#E53935" android:pathData="M9,15h30a3,3 0 0 1 3,3v19a3,3 0 0 1 -3,3h-30a3,3 0 0 1 -3,-3v-19a3,3 0 0 1 3,-3z" />
    <path android:fillColor="#B71C1C" android:pathData="M9,15h30a3,3 0 0 1 3,3v5h-36v-5a3,3 0 0 1 3,-3z" />
    <path android:fillColor="#7F0000" android:pathData="M6,23h36v1.5h-36z" />
    <path android:fillColor="#FFC233" android:pathData="M21,20h6v8h-6z" />
    <path android:fillColor="#FFFFFF" android:fillAlpha="0.25" android:pathData="M10,17h28v1.5h-28z" />'
cat > "$OUT/drawable/icon.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="96dp" android:height="96dp" android:viewportWidth="48" android:viewportHeight="48">
$BOX
</vector>
XML
cat > "$OUT/drawable/banner.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="320dp" android:height="180dp" android:viewportWidth="320" android:viewportHeight="180">
    <path android:fillColor="#263238" android:pathData="M0,0h320v180h-320z" />
    <group android:translateX="90" android:translateY="20" android:scaleX="2.9167" android:scaleY="2.9167">
$BOX
    </group>
</vector>
XML
