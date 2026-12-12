# Inference on device

Polyphemus forecasts blood glucose on the phone. An exported ExecuTorch model runs on the CPU
through XNNPACK and returns a median forecast with an uncertainty band. Nothing is sent anywhere to
make a forecast.

The model contract is specified once, for the whole suite, in
[`SPEC/inference.md`](https://github.com/0xdeadf1sh/polyphemus-common/blob/main/SPEC/inference.md)
in polyphemus-common (checked out beside this repository at `../polyphemus-common`). Section numbers
cited in this repository's code refer to that document.

## Loading a model

Models come from [polyphemus-ai](https://github.com/0xdeadf1sh/polyphemus-ai): an XNNPACK `.pte`,
its `descriptor.json` and the head file the descriptor names.

- **Import a zip** under **Models → Import zip**, one model per zip. Zoo bundles (classical
  baselines, LSTM, PatchTST, Chronos-Bolt and others) import the same way.
- **Or push the files** into the app's `files/models/` directory:

  ```sh
  adb push my.xnnpack.pte my.descriptor.json /sdcard/Android/data/<package>/files/models/
  ```

**Models → Compare** ranks the installed models on the same windows.

## What the app adds

- **Smoothing.** A causal filter on the glucose input, with an adjustable window.
- **Band correction.** The band can be refitted to your own history from the model's screen. It
  changes the band that is drawn, never the median, the alarms or the dose calculator.
- **Personal adapter.** A small LoRA adapter can be trained on the phone from your own data. It is
  refused if it weakens the model's response to insulin.
- **Fail closed.** A model that cannot run, or an adapter that cannot be applied, produces no
  forecast rather than a wrong one.
