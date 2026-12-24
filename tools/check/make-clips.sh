#!/bin/sh
# Test clips shaped like the camera's: 10-bit 4:2:2, H.265 and H.264, plus a rotated one with 24-bit PCM sound.
set -e
mkdir -p /tmp/clips && cd /tmp/clips
python3 -I - <<'P'
import array
W,H=1920,1080
ramp=array.array('H',[x%1024 for x in range(W)])
bars=array.array('H',[300+(x//240)*60 for x in range(W)])
y=(ramp*(H//2)+bars*(H//2)).tobytes()
g=array.array('H',[512]*(W//2)); cu=array.array('H',[400+(x//120)*30 for x in range(W//2)]); cv=array.array('H',[620-(x//120)*30 for x in range(W//2)])
f=y+(g*(H//2)+cu*(H//2)).tobytes()+(g*(H//2)+cv*(H//2)).tobytes()
open('ramp.yuv','wb').write(f*12)
P
IN="-f rawvideo -pix_fmt yuv422p10le -s 1920x1080 -r 24000/1001 -i ramp.yuv"
FULL="-color_range pc -colorspace bt709"
ffmpeg -v error -y $IN -c:v libx265 -x265-params lossless=1:log-level=error:range=full -pix_fmt yuv422p10le $FULL -tag:v hvc1 hevc422.mp4
ffmpeg -v error -y $IN -c:v libx264 -qp 0 -profile:v high444 -pix_fmt yuv422p10le $FULL h264_422.mp4
ffmpeg -v error -y -f lavfi -i testsrc2=s=640x360:r=25:d=1 -f lavfi -i sine=440:r=48000:d=1 -ac 2 -c:v libx264 -c:a pcm_s24le -f mov r.mov
ffmpeg -v error -y -display_rotation:v:0 -90 -i r.mov -c copy -f mov rotated.mp4
