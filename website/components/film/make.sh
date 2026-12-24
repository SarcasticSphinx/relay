#!/bin/sh
# Makes the site's light copies of the film: sh make.sh "path of the film.mp4"
set -e
OUT=$(cd "$(dirname "$0")" && pwd)
ffmpeg -v error -y -i "$1" -c:v libx264 -preset slow -crf 25 -pix_fmt yuv420p -c:a aac -b:a 128k -movflags +faststart "$OUT/large.mp4"
ffmpeg -v error -y -i "$1" -vf "scale=960:-2:flags=lanczos,fps=30" -c:v libx264 -preset slow -crf 24 -pix_fmt yuv420p -c:a aac -b:a 96k -movflags +faststart "$OUT/small.mp4"
ffmpeg -v error -y -ss 1.4 -i "$1" -frames:v 1 -vf "scale=1280:-1:out_range=full" -strict unofficial -q:v 4 "$OUT/still.jpg"
