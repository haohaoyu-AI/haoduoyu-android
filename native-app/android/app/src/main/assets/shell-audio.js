// The site owns MediaRecorder, transcription and the edit buffer. Android only
// guards the interval before the site receives a stream and the Activity lifetime.
function attachShellAudio(port, send) {
  const devices = navigator.mediaDevices;
  const installed = Symbol.for("haoduoyu.android.voice");
  if (!devices?.getUserMedia || devices[installed]) return;
  devices[installed] = true;
  const open = devices.getUserMedia.bind(devices);
  let acquiring = false, generation = 0, currentStream, permissionReply;
  port.addEventListener("message", event => {
    if (event.data !== "audio-allowed" && event.data !== "audio-denied") return;
    permissionReply?.(event.data === "audio-allowed");
    permissionReply = null;
  });
  port.start();
  const stopTracks = stream => stream?.getAudioTracks().forEach(track => track.stop());
  document.addEventListener("click", event => {
    if (acquiring && event.target.closest('[data-action="voice-toggle"]')) {
      event.preventDefault();
      event.stopImmediatePropagation();
    }
  }, true);
  const capture = async constraints => {
    if (!constraints?.audio || constraints.video) return open(constraints);
    const ticket = generation;
    acquiring = true;
    try {
      // Some WebView versions enumerate zero inputs before onPermissionRequest
      // when Android's runtime permission is missing. Ask on this gesture first.
      const allowed = await new Promise(resolve => {
        permissionReply = resolve;
        send({requestAudio:true});
      });
      if (!allowed) throw new DOMException("麦克风权限未授予", "NotAllowedError");
      if (ticket !== generation) throw new DOMException("录音已取消", "AbortError");
      const stream = await open(constraints);
      if (ticket !== generation) {
        stopTracks(stream);
        throw new DOMException("录音已取消", "AbortError");
      }
      currentStream = stream;
      return stream;
    } finally { if (ticket === generation) acquiring = false; }
  };
  devices.getUserMedia = capture;
  const background = () => {
    generation++;
    acquiring = false;
    // Finish the current utterance through the website's own stop button,
    // then release the input even if the renderer pauses before onstop runs.
    if (currentStream?.active) {
      document.querySelector('[data-action="voice-toggle"].is-recording')?.click();
      stopTracks(currentStream);
    }
    currentStream = null;
  };
  window.addEventListener("haoduoyu:audio-background", background);
  window.addEventListener("pagehide", background);
  document.addEventListener("visibilitychange", () => {
    // The Android runtime permission dialog can temporarily hide the WebView.
    if (document.hidden && currentStream?.active) background();
  });
  // NotReadableError also covers an unavailable input or a system audio route
  // which could not start. The browser cannot identify another app as the cause.
  const toasts = document.getElementById("toasts");
  if (toasts) new MutationObserver(records => {
    for (const record of records) for (const node of record.addedNodes)
      if (node.textContent === "麦克风正被其他应用占用，请稍后重试。")
        node.textContent = "麦克风未能启动，请检查系统麦克风开关和正在录音的应用后重试。";
  }).observe(toasts, {childList:true});
}
