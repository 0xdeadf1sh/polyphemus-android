# Encrypted analysis

Polyphemus sends face, eye, retina, skin and tongue photos to models on a remote server without the
server seeing the photo, the answers entered with it, or the result. It uses CKKS, a fully
homomorphic encryption scheme, through [OpenFHE](https://github.com/openfheorg/openfhe-development).

## How it works

1. **Access code.** Analysis is on by default and sends nothing until it has the server's address, set
   under **Analysis server** in Settings, and a six-digit access code, entered under
   **Settings → Polyphemus server settings**.
2. **Models.** The phone downloads the server's model packs and checks each file's SHA-256 before use.
   The packs on the phone are listed under **Models → Embedding**, each with its version and download
   date. **Sync** there asks the server for newer ones, and **Update** downloads the changed files. An
   analysis also downloads them first.
3. **Keys.** The phone makes one CKKS key set. The secret key stays on the phone. The evaluation
   keys, which let the server compute but not decrypt, are uploaded once. When a model update needs
   keys the set does not hold, or the server drops the set, the app offers to make and upload a new one.
4. **Photo.** A photo is taken or picked under **Twin → Captures**. The phone computes the model's
   input from it and encrypts that input.
5. **Analysis.** The server evaluates the model on the encrypted input and returns an encrypted
   result. The phone decrypts it and shows it under **Twin → Reports**.

## What leaves the phone

| | |
| --- | --- |
| **Sent encrypted** | The input computed from the photo, the capture date, the image type, the age, sex, condition and skin-site answers, and the evaluation keys. |
| **Visible to the server** | The time and size of each request, the model addressed, the access code, and the phone's network address. |
| **Never sent** | The photo, anything unencrypted, the secret key, and the decrypted results. |

The agent can ask this server for its list of models, their scores and the analyses left. The
server then also sees which model was asked about. The agent starts an analysis on a tap, or by
itself with **Settings → Agent → Analyze without asking** on. The decrypted result goes to the
agent's own llama.cpp server, readable, if that server may read photo reports.

A plain `http://` server address is refused unless allowed for that host. **Offline** stops all
analysis requests.

On the phone, captures and reports are each stored encrypted under their own Android Keystore key.
With **Keep reports** off, a result is held in memory only.

## Building

```sh
scripts/build-openfhe-android.sh
```

This cross-builds OpenFHE 1.6.1 for each ABI into `fhe/third_party/install/`. Another location can
be given with the Gradle property `polyphemus.openfhe.prefix` or the environment variable
`POLYPHEMUS_OPENFHE_PREFIX`.

Without OpenFHE, debug builds succeed and the app shows analysis as "Not in this build". Release
builds fail unless `-Ppolyphemus.fhe.stub=true` is passed.
