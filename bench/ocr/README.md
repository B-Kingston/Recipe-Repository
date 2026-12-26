# OCR benchmark

`benchmark.py` measures the production RapidOCR ONNX-tiny pipeline on JPEG
screenshots. It uses the same 160-frame cap as `blood/pkg/media`. When a larger
uniform frame set is supplied, it selects exactly 160 evenly spaced frames
rather than losing almost half the set to a ceil stride. Both raw engine
readings and the final production `clean_ocr_reading`/`collapse_ocr_readings`
output are reported; the latter is invoked through the app's `--clean-ocr`
command so this script does not carry a second cleanup implementation.

Build the image once with `docker build -t kindle-recipes:ocr .`, then:

```sh
docker run --rm --user root \
  -v "$PWD":/workspace -v recipe-data:/data -w /workspace \
  -e MEDIA_OCR_SCORE_THRESHOLD=0.70 \
  kindle-recipes:ocr \
  /opt/media-venv/bin/python bench/ocr/benchmark.py \
  --frames-dir /workspace/bench/ocr/data/<reel>/frames \
  --frame-step-seconds 1.0 \
  --output /workspace/bench/ocr/data/<reel>/results/tiny.json
```

Set `--frame-step-seconds` to the extraction grid before any benchmark
thinning (0.25 for the nominal production 4 Hz default). For an adaptive plan,
pass `--timestamps-file path/to/timestamps.json` containing one source second
per JPEG; it takes precedence over the fixed step. The selected source indexes
and seconds are included in the report and passed into the production cleaner,
so a capped set does not acquire fake consecutive timestamps.

`--expected-file` is optional; without it the report gives frame coverage,
final snippets, and safety checks instead of recall/precision. The default
line-confidence threshold is 0.70; override it with
`MEDIA_OCR_SCORE_THRESHOLD` when testing another calibration. The
`production.invalid_symbol_tokens` and `production.digit_soup_tokens` lists are
hard checks for random symbols and counter-like OCR failures.

The engine envelope follows the app's contract: each frame carries `lines`
(visual rows, top to bottom, with scores), `text` (the rows joined by newlines),
and `skipped` (true when the engine found no text on the frame).
