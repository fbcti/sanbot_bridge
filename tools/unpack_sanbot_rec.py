#!/usr/bin/env python3
"""Unpack a Sanbot/Qihan .rec recording and remux it with FFmpeg."""

from __future__ import annotations

import argparse
import shutil
import struct
import subprocess
import sys
from pathlib import Path


PACKET_HEADER_SIZE = 32
VIDEO_PACKET_TYPES = {1, 2}
AUDIO_PACKET_TYPE = 3


def find_packet_data_offset(data: bytes) -> int:
    """Find the packet header preceding the first H.264 SPS NAL unit."""
    start_code = b"\x00\x00\x00\x01"
    position = 0

    while True:
        nal_offset = data.find(start_code, position)
        if nal_offset < 0:
            break

        if nal_offset >= PACKET_HEADER_SIZE and nal_offset + 4 < len(data):
            nal_type = data[nal_offset + 4] & 0x1F
            header_offset = nal_offset - PACKET_HEADER_SIZE
            if nal_type == 7:
                payload_size = struct.unpack_from("<I", data, header_offset)[0]
                packet_type = data[header_offset + 20]
                packet_end = nal_offset + payload_size
                if packet_type in VIDEO_PACKET_TYPES and packet_end <= len(data):
                    return header_offset

        position = nal_offset + 1

    raise ValueError("Could not locate the first wrapped H.264 SPS packet")


def unpack_recording(source: Path, video_path: Path, audio_path: Path) -> tuple[int, int]:
    data = source.read_bytes()
    position = find_packet_data_offset(data)
    video_packets = 0
    audio_packets = 0

    with video_path.open("wb") as video, audio_path.open("wb") as audio:
        while position < len(data):
            remaining = len(data) - position
            if remaining < PACKET_HEADER_SIZE:
                raise ValueError(f"Truncated packet header at byte {position}")

            payload_size = struct.unpack_from("<I", data, position)[0]
            packet_type = data[position + 20]
            payload_start = position + PACKET_HEADER_SIZE
            payload_end = payload_start + payload_size

            if payload_size == 0 or payload_end > len(data):
                raise ValueError(
                    f"Invalid payload size {payload_size} in packet at byte {position}"
                )

            payload = data[payload_start:payload_end]
            if packet_type in VIDEO_PACKET_TYPES:
                video.write(payload)
                video_packets += 1
            elif packet_type == AUDIO_PACKET_TYPE:
                audio.write(payload)
                audio_packets += 1
            else:
                raise ValueError(
                    f"Unsupported packet type {packet_type} at byte {position}"
                )

            position = payload_end

    return video_packets, audio_packets


def remux(video_path: Path, audio_path: Path, output: Path, frame_rate: int) -> None:
    ffmpeg = shutil.which("ffmpeg")
    if ffmpeg is None:
        raise RuntimeError("FFmpeg was not found on PATH")

    command = [
        ffmpeg,
        "-hide_banner",
        "-y",
        "-fflags",
        "+genpts",
        "-r",
        str(frame_rate),
        "-f",
        "h264",
        "-i",
        str(video_path),
    ]

    if audio_path.stat().st_size:
        command += [
            "-f",
            "alaw",
            "-ar",
            "8000",
            "-ac",
            "1",
            "-i",
            str(audio_path),
        ]

    command += ["-c:v", "copy"]
    if audio_path.stat().st_size:
        command += ["-c:a", "aac", "-b:a", "32k"]
    command += ["-movflags", "+faststart", str(output)]

    subprocess.run(command, check=True)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="Sanbot .rec input file")
    parser.add_argument("output", type=Path, nargs="?", help="Output MP4 path")
    parser.add_argument(
        "--frame-rate",
        type=int,
        default=20,
        help="Video frame rate (default: 20)",
    )
    parser.add_argument(
        "--keep-streams",
        action="store_true",
        help="Keep the extracted .h264 and .alaw streams next to the MP4",
    )
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    source = args.input.resolve()
    output = (args.output or source.with_suffix(".mp4")).resolve()

    if not source.is_file():
        print(f"Input file does not exist: {source}", file=sys.stderr)
        return 2
    if source == output:
        print("Input and output paths must differ", file=sys.stderr)
        return 2

    output.parent.mkdir(parents=True, exist_ok=True)

    if args.keep_streams:
        video_path = output.with_suffix(".h264")
        audio_path = output.with_suffix(".alaw")
        video_packets, audio_packets = unpack_recording(
            source, video_path, audio_path
        )
        remux(video_path, audio_path, output, args.frame_rate)
    else:
        video_path = output.with_suffix(".tmp.h264")
        audio_path = output.with_suffix(".tmp.alaw")
        try:
            video_packets, audio_packets = unpack_recording(
                source, video_path, audio_path
            )
            remux(video_path, audio_path, output, args.frame_rate)
        finally:
            video_path.unlink(missing_ok=True)
            audio_path.unlink(missing_ok=True)

    print(
        f"Created {output} from {video_packets} video packets "
        f"and {audio_packets} audio packets"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
