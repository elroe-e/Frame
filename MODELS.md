# Models

Frame downloads a model when it is first needed, checks it against a fixed SHA-256 sum and keeps it in the app's own storage. No picture leaves the phone. The addresses, sizes and sums are in `ai/Models.kt`.

| Model | Used for | Source | License |
|---|---|---|---|
| EdgeTAM, 512 px, 2 memory frames (`edgetam_S512_m2_fp16`, `edgetam_S512_m2_npu_sm8650`) | Following a subject through a clip | [litert-community/MediaPipe-MaskTracker-EdgeTAM](https://huggingface.co/litert-community/MediaPipe-MaskTracker-EdgeTAM), revision `c9daf43`, converted by Google from [Meta's checkpoint](https://github.com/facebookresearch/EdgeTAM) | Apache 2.0 |

EdgeTAM and SAM 2: Copyright Meta Platforms, Inc. and affiliates. RepViT: the RepViT authors. All three are under the Apache License 2.0.

## Libraries that run them

- [LiteRT](https://github.com/google-ai-edge/LiteRT) 2.5.0 by Google, Apache License 2.0.
- Qualcomm's `qnn-runtime` 2.53.0, for the AI part of Snapdragon chips. This one is not open source. Its [license](https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf) allows shipping it inside an app, but not on its own, so it is a build dependency and not part of this repository. Frame also runs without it, on the graphics chip.
