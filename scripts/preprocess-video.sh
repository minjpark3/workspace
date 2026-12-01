#!/usr/bin/env bash
# 4K 원본을 AI 에 통째로 보내지 않기 위한 전처리.
#  1) 장면 전환 키프레임 이미지 추출 (최대 20장, 저해상도)
#  2) 음성 추출(16kHz mono) → whisper 가 설치돼 있으면 자막 텍스트 생성
#  3) CONTENT_ID 를 주면 자막을 MJ OS 로 보내 제목·설명·해시태그·편집 구간을 받아온다
#
# 사용: ./scripts/preprocess-video.sh 영상.mp4 [CONTENT_ID]
# 필요: ffmpeg, jq, (선택) whisper  — 데스크톱/맥에서 실행 권장
set -euo pipefail
IN="${1:?영상 파일 경로}"
CONTENT_ID="${2:-}"
OUT="${IN%.*}_prep"
mkdir -p "$OUT/frames"

ffmpeg -hide_banner -loglevel error -i "$IN" \
  -vf "select='gt(scene,0.35)',scale=640:-2" -vsync vfr -frames:v 20 "$OUT/frames/%03d.jpg"
ffmpeg -hide_banner -loglevel error -y -i "$IN" -vn -ac 1 -ar 16000 "$OUT/audio.wav"
echo "키프레임 $(ls "$OUT/frames" | wc -l)장, 음성 추출 완료 → $OUT"

if command -v whisper >/dev/null 2>&1; then
  whisper "$OUT/audio.wav" --language ko --model small --output_format txt --output_dir "$OUT" >/dev/null
  echo "자막 생성 완료 → $OUT/audio.txt"
else
  echo "whisper 가 없어 자막은 건너뜀 (pip install openai-whisper)"
fi

if [ -n "$CONTENT_ID" ] && [ -f "$OUT/audio.txt" ]; then
  : "${MJOS_URL:=http://127.0.0.1:8080}"
  : "${MJOS_API_KEY:?MJOS_API_KEY 환경 변수 필요}"
  jq -n --rawfile t "$OUT/audio.txt" --arg k "키프레임 $(ls "$OUT/frames" | wc -l)장 (장면 전환 기준)" \
     '{transcript: $t, keyframeNotes: $k}' \
  | curl -sf -X POST "$MJOS_URL/api/content/$CONTENT_ID/metadata" \
      -H "X-API-Key: $MJOS_API_KEY" -H "Content-Type: application/json" -d @- \
  | jq -r .result | tee "$OUT/metadata.txt"
fi
