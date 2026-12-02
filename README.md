# KadrAI

Android app for image-to-video generation.

## Build

GitHub Actions builds a debug APK on every push to `main`. Download it from the workflow run's Artifacts section.

## Current integration status

The app provides image selection, prompt entry, generation request handling, progress polling, and video playback. To generate real videos, configure an image-to-video API endpoint that accepts multipart form data (`image`, `prompt`) and returns JSON containing `job_id`; the status endpoint must return `status` and, on completion, `video_url`. The API endpoint and optional bearer token are configured in the app. A compatible Wan 2.2 inference service is required; the app does not bundle model weights or provide inference hosting.