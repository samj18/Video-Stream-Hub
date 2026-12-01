package com.streamsim.web;

/** The small HTML pages served by the app (same colours as the desktop UI). */
final class Pages {

    private Pages() {
    }

    private static final String HEAD = """
            <!doctype html><html lang="en"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Stream Hub</title>
            <style>
              :root { --bg:#061228; --panel:#0c1d3d; --accent:#5b3df5; --text:#e8ecf6; --muted:#8fa0c4; }
              * { box-sizing:border-box; }
              body { margin:0; background:var(--bg); color:var(--text); font:15px system-ui,Segoe UI,Roboto,sans-serif; }
              main { max-width:1100px; margin:0 auto; padding:24px; }
              h1 { font-size:20px; margin:0 0 4px; } h2 { font-size:15px; margin:24px 0 8px; color:var(--muted); font-weight:600; }
              p { color:var(--muted); margin:4px 0 12px; }
              video { width:100%; background:#020813; border-radius:10px; max-height:72vh; }
              button { background:var(--accent); color:#fff; border:0; border-radius:8px; padding:9px 18px; font-size:14px; cursor:pointer; }
              button:hover { background:#7358ff; } button:disabled { opacity:.45; cursor:default; }
              code, pre { background:var(--panel); border-radius:6px; padding:2px 6px; color:#cdd6f0; }
              pre { padding:10px 12px; overflow:auto; }
              .row { display:flex; gap:10px; align-items:center; flex-wrap:wrap; margin:10px 0; }
              #status { color:var(--muted); }
            </style></head><body><main>
            <h1>Stream Hub</h1>
            """;

    private static final String TAIL = "</main></body></html>";

    /** One mounted stream, for the list page at "/". */
    record MountView(String path, String kind) {
    }

    /** "/" when several streams share the address: a link to each. */
    static String directory(java.util.List<MountView> mounts) {
        StringBuilder sb = new StringBuilder(HEAD).append("<p>Streams published on this address:</p><ul>");
        for (MountView m : mounts) {
            String p = escape(m.path());
            switch (m.kind()) {
                case "WEBRTC" -> sb.append("<li>WebRTC: <a href=\"/").append(p).append("\">/").append(p)
                        .append("</a> (WHEP: <code>/").append(p).append("/whep</code>)</li>");
                case "HLS" -> sb.append("<li>HLS: <a href=\"/").append(p).append("/\">/").append(p)
                        .append("/</a> (playlist: <code>/").append(p).append("/index.m3u8</code>)</li>");
                default -> sb.append("<li>HTTP file: <a href=\"/").append(p).append("/player\">player</a> - raw file with Range: <code>/")
                        .append(p).append("</code></li>");
            }
        }
        return sb.append("</ul>").append(TAIL).toString();
    }

    static String webrtc(String path) {
        String p = escape(path);
        return new StringBuilder(HEAD).append("""
                <p>Live stream over WebRTC (WHEP endpoint: <code>/@P@/whep</code>).</p>
                <video id="v" autoplay muted playsinline controls></video>
                <div class="row"><button id="play">Connect</button><button id="stop" disabled>Disconnect</button><span id="status">idle</span></div>
                <script>
                let pc = null, location_ = null;
                const $ = id => document.getElementById(id);
                function setStatus(t){ $('status').textContent = t; }
                async function connect(){
                  $('play').disabled = true; setStatus('connecting...');
                  pc = new RTCPeerConnection();
                  pc.addTransceiver('video', {direction:'recvonly'});
                  pc.ontrack = e => { $('v').srcObject = e.streams[0] || new MediaStream([e.track]); };
                  pc.onconnectionstatechange = () => { setStatus(pc.connectionState);
                    if (['failed','closed'].includes(pc.connectionState)) disconnect(); };
                  await pc.setLocalDescription(await pc.createOffer());
                  await new Promise(res => {                      // WHEP is one round trip: send the complete offer
                    if (pc.iceGatheringState === 'complete') return res();
                    pc.onicegatheringstatechange = () => pc.iceGatheringState === 'complete' && res();
                    setTimeout(res, 2000);
                  });
                  const r = await fetch('/@P@/whep', {method:'POST', headers:{'Content-Type':'application/sdp'}, body: pc.localDescription.sdp});
                  if (!r.ok) { setStatus('server error ' + r.status + ' ' + await r.text()); disconnect(); return; }
                  location_ = r.headers.get('Location');
                  await pc.setRemoteDescription({type:'answer', sdp: await r.text()});
                  $('stop').disabled = false;
                }
                function disconnect(){
                  if (location_) fetch(location_, {method:'DELETE'}).catch(()=>{});
                  if (pc) pc.close(); pc = null; location_ = null;
                  $('v').srcObject = null; $('play').disabled = false; $('stop').disabled = true;
                }
                $('play').onclick = () => connect().catch(e => { setStatus('error: ' + e); disconnect(); });
                $('stop').onclick = () => { disconnect(); setStatus('idle'); };
                connect().catch(e => setStatus('error: ' + e));
                </script>
                """.replace("@P@", p)).append(TAIL).toString();
    }

    static String file(String path) {
        String p = escape(path);
        return new StringBuilder(HEAD)
                .append("<h2>HTTP file with Range requests</h2>")
                .append("<p>Seek freely: the browser / player requests just the byte ranges it needs.</p>")
                .append("<video controls preload=\"metadata\" src=\"/").append(p).append("\"></video>")
                .append("<p>Direct link for VLC, ffplay, curl: <code>/").append(p).append("</code></p>")
                .append("<pre>curl -r 0-99 -i http://&lt;this-pc&gt;/").append(p).append("</pre>")
                .append(TAIL).toString();
    }

    /** HLS viewer: native HLS (Safari, iOS, some Edge) or hls.js (loaded from a CDN, so the viewer PC needs internet). */
    static String hls(String path) {
        String p = escape(path);
        return new StringBuilder(HEAD)
                .append("<p>Live HLS stream. Direct link for VLC / ffplay / players: <code>/").append(p).append("/index.m3u8</code></p>")
                .append("<video id=\"v\" controls autoplay muted playsinline></video>")
                .append("<p id=\"status\">Loading...</p>")
                .append("<script src=\"https://cdn.jsdelivr.net/npm/hls.js@1\"></script>")
                .append("<script>")
                .append("const v=document.getElementById('v'),st=document.getElementById('status'),src='/").append(p).append("/index.m3u8';")
                .append("if(v.canPlayType('application/vnd.apple.mpegurl')){v.src=src;st.textContent='Native HLS';}")
                .append("else if(window.Hls&&Hls.isSupported()){const h=new Hls({lowLatencyMode:true});h.loadSource(src);h.attachMedia(v);")
                .append("h.on(Hls.Events.ERROR,(e,d)=>{if(d.fatal){st.textContent='Error: '+d.details;}});st.textContent='hls.js';}")
                .append("else{st.textContent='This browser cannot play HLS - open the link in VLC.';}")
                .append("</script>")
                .append(TAIL).toString();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
