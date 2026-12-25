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
# Frame n has luma 100 + n; the tone starts at 0.5 s.
ffmpeg -v error -y -f lavfi -i "color=black:s=640x360:r=25:d=2,format=yuv420p10le,geq=lum='(100+N)*4':cb=512:cr=512" -f lavfi -i "aevalsrc='0.2*sin(2*PI*1000*t)*gte(t,0.5)':s=48000:d=2" \
  -c:v libx265 -x265-params qp=4:keyint=50:bframes=3:log-level=error -tag:v hvc1 -c:a pcm_s16le -ac 2 -f mov counter.mp4
# Two discs over a shaded picture, for the masks. The red one moves 6 pixels a frame and is gone in frames 60 to 69; the blue one stands still.
ffmpeg -v error -y -f lavfi -i "color=black:s=640x360:r=25:d=3.2,format=gbrp,geq=r='if(lt(hypot(X-80-6*N,Y-180),40)*not(between(N,60,69)),210,if(lt(hypot(X-500,Y-290),35),40,90+X/16))':g='if(lt(hypot(X-80-6*N,Y-180),40)*not(between(N,60,69)),50,if(lt(hypot(X-500,Y-290),35),60,90+Y/12))':b='if(lt(hypot(X-80-6*N,Y-180),40)*not(between(N,60,69)),50,if(lt(hypot(X-500,Y-290),35),210,100))'" \
  -c:v libx265 -x265-params qp=4:keyint=20:log-level=error -pix_fmt yuv420p10le -colorspace bt709 -color_range tv -vf scale=out_color_matrix=bt709:out_range=tv -tag:v hvc1 discs.mp4
# How files say what they hold: tags-<name>.mp4, all 10-bit but the last.
tagged() { n=$1; f=$2; shift 2; ffmpeg -v error -y -f lavfi -i "color=gray:s=128x72:r=25:d=0.2" -c:v libx265 -x265-params log-level=error -pix_fmt $f -tag:v hvc1 -movflags use_metadata_tags "$@" tags-$n.mp4; }
WIDE="-colorspace bt2020nc -color_primaries bt2020"; PHONE="-metadata com.android.version=16"
tagged plain yuv420p10le
tagged sdr yuv420p10le -colorspace bt709 -color_primaries bt709 -color_trc bt709
tagged pq yuv420p10le $WIDE -color_trc smpte2084
tagged phone-pq yuv420p10le $WIDE -color_trc smpte2084 $PHONE
tagged phone-hlg yuv420p10le $WIDE -color_trc arib-std-b67 $PHONE
tagged phone-log yuv420p10le $WIDE $PHONE
tagged phone-sdr yuv420p10le -colorspace bt709 -color_primaries bt709 -color_trc bt709 $PHONE
tagged iphone-log yuv422p10le $WIDE -metadata com.apple.quicktime.make=Apple
tagged sony yuv422p10le -brand XAVC
tagged old yuv420p
