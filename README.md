# Jarvis

A small Android app for talking to a self-hosted [Hermes Agent](https://hermes-agent.nousresearch.com) hands-free.

Tap **Talk** and speak. Jarvis sends what you said to Hermes, reads the reply aloud, then listens again, until you tap **Stop** or say "stop" or "goodbye". Hermes keeps the conversation going until you tap **New chat**.

Speech recognition and the spoken voice are your phone's own (Settings → General management → Language → Text-to-speech on Samsung).

## Install

Download `jarvis.apk` from the [latest release](../../releases/latest) on your phone and open it. Android will ask you to allow installing from your browser the first time.

## Setup

1. **Settings** in the app:
   - **Server URL**: the https address where Hermes' API is reachable. The app calls `<url>/v1/chat/completions`.
   - **Hermes API key**: the `API_SERVER_KEY` from your Hermes install.
2. If the server is behind Cloudflare Access, tap **Sign in** once and enter the emailed code. The app reuses that login for API calls.

## Server side

Hermes' API server (the `api_server` platform, OpenAI-compatible) must be reachable at `<url>/v1/`. With a Cloudflare Tunnel, add a published route for the same hostname with path `v1` pointing at the Hermes API port.

## Build

GitHub Actions builds and signs the APK on every push to `main` and publishes it as a release. It needs two repo secrets: `KEYSTORE_B64` (base64 of the release keystore) and `KEYSTORE_PASSWORD` (key alias `jarvis`).
