package com.example.audio

import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-allocation-hot-loop HTTP + RFC 6455 WebSocket server for Zero-Install Browser / OBS Link.
 * Reuses a single pre-allocated output frame buffer so streaming produces zero per-packet GC churn.
 */
class LocalWebObsServer(
    private val port: Int,
    private val onClientCountChanged: (Int) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val wsClients = CopyOnWriteArrayList<WsClient>()
    private var reusableWsFrame = ByteArray(4096)

    private data class WsClient(val socket: Socket, val out: OutputStream)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        serverSocket = ss

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = ss.accept()
                    client.tcpNoDelay = true
                    Thread({ handleConnection(client) }, "NoMic-WebClient").start()
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "NoMic-WebServer").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        wsClients.forEach { runCatching { it.socket.close() } }
        wsClients.clear()
        onClientCountChanged(0)
        acceptThread = null
    }

    /**
     * Broadcasts a direct ByteBuffer slice [0..length) to connected WebSocket clients using a single
     * reusable frame buffer. Completely skips all work when zero browser clients are connected.
     */
    fun broadcastDirectFrame(src: ByteBuffer, length: Int) {
        if (wsClients.isEmpty()) return
        val headerSize = when {
            length < 126 -> 2
            length <= 65535 -> 4
            else -> 10
        }
        val totalLen = headerSize + length
        if (reusableWsFrame.size < totalLen) {
            reusableWsFrame = ByteArray(totalLen)
        }
        val frame = reusableWsFrame
        frame[0] = 0x82.toByte() // FIN + Binary
        when {
            length < 126 -> frame[1] = length.toByte()
            length <= 65535 -> {
                frame[1] = 126.toByte()
                frame[2] = ((length ushr 8) and 0xFF).toByte()
                frame[3] = (length and 0xFF).toByte()
            }
            else -> {
                frame[1] = 127.toByte()
                for (i in 0 until 8) {
                    frame[2 + i] = ((length.toLong() ushr (56 - i * 8)) and 0xFFL).toByte()
                }
            }
        }
        src.position(0)
        src.get(frame, headerSize, length)

        var removedAny = false
        for (client in wsClients) {
            try {
                synchronized(client.out) {
                    client.out.write(frame, 0, totalLen)
                }
            } catch (_: Exception) {
                wsClients.remove(client)
                runCatching { client.socket.close() }
                removedAny = true
            }
        }
        if (removedAny) {
            onClientCountChanged(wsClients.size)
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val wsKey = headers["sec-websocket-key"]
            val out = socket.getOutputStream()
            if (wsKey != null && requestLine.contains("/ws")) {
                val acceptKey = computeWebSocketAccept(wsKey)
                val response = buildString {
                    append("HTTP/1.1 101 Switching Protocols\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Accept: $acceptKey\r\n\r\n")
                }
                out.write(response.toByteArray(Charsets.UTF_8))
                out.flush()

                val wsClient = WsClient(socket, out)
                wsClients.add(wsClient)
                onClientCountChanged(wsClients.size)

                val input = socket.getInputStream()
                val sink = ByteArray(64)
                while (running.get() && input.read(sink) != -1) {
                    // Drain client frames
                }
                wsClients.remove(wsClient)
                onClientCountChanged(wsClients.size)
                runCatching { socket.close() }
            } else {
                val htmlBytes = WEB_RECEIVER_HTML.toByteArray(Charsets.UTF_8)
                val header = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/html; charset=utf-8\r\n")
                    append("Content-Length: ${htmlBytes.size}\r\n")
                    append("Cache-Control: no-store\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(header.toByteArray(Charsets.UTF_8))
                out.write(htmlBytes)
                out.flush()
                socket.close()
            }
        } catch (_: Exception) {
            runCatching { socket.close() }
        }
    }

    private fun computeWebSocketAccept(key: String): String {
        val magic = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest((key + magic).toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sha1, Base64.NO_WRAP)
    }

    companion object {
        private val WEB_RECEIVER_HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>NoMic NoWorries Studio</title>
<style>
  * { box-sizing:border-box; }
  body { margin:0; background:#090B0E; color:#F1F5F9; font-family:system-ui,-apple-system,sans-serif; display:flex; align-items:center; justify-content:center; min-height:100vh; padding:16px; }
  .unit { width:min(520px,96vw); background:#12151C; border:1px solid #242B38; border-radius:22px; padding:24px; box-shadow:0 24px 60px rgba(0,0,0,.55); }
  .head { display:flex; align-items:center; justify-content:space-between; margin-bottom:16px; }
  h1 { margin:0; font-size:14px; letter-spacing:.16em; color:#22E58B; font-family:monospace; }
  .pill { font-family:monospace; font-size:11px; padding:5px 10px; border-radius:999px; background:#07090C; border:1px solid #252E3D; color:#38BDF8; }
  .row { display:flex; gap:10px; align-items:center; margin-bottom:14px; flex-wrap:wrap; }
  button { background:#22E58B; color:#090B0E; border:0; border-radius:10px; padding:10px 16px; font-weight:700; cursor:pointer; font-size:13px; }
  button.sec { background:#1A202B; color:#E2E8F0; border:1px solid #2A3444; }
  button.sec.on { background:#113627; color:#22E58B; border-color:#22E58B; }
  .meter-row { display:grid; grid-template-columns:68px 1fr; align-items:center; gap:10px; margin:7px 0; }
  .m-lbl { font-family:monospace; font-size:11px; color:#8C98AB; }
  .bar-bg { height:10px; background:#07090C; border-radius:5px; overflow:hidden; border:1px solid #1C2330; }
  .bar { height:100%; width:0%; background:linear-gradient(90deg,#22E58B,#FFB020 76%,#FF3B5C); transition:width 40ms linear; }
  .bar.nr { background:linear-gradient(90deg,#38BDF8,#22E58B); }
  .grid { display:grid; grid-template-columns:1fr 1fr; gap:12px; margin-top:14px; }
  .ctrl { background:#0B0E14; border:1px solid #1E2532; border-radius:12px; padding:12px; }
  label { display:flex; justify-content:space-between; font-size:11px; font-family:monospace; color:#8C98AB; margin-bottom:6px; }
  input[type=range] { width:100%; accent-color:#22E58B; }
  select { width:100%; background:#141923; color:#F1F5F9; border:1px solid #2A3444; border-radius:8px; padding:7px 8px; font-size:12px; }
</style>
</head>
<body>
<div class="unit">
  <div class="head">
    <h1>NOMIC NOWORRIES // STUDIO</h1>
    <span id="status" class="pill">IDLE</span>
  </div>
  <div class="row">
    <button id="btnStart">Listen Live</button>
    <button id="btnRec" class="sec">Rec WAV</button>
    <button id="btnSwap" class="sec">Voice: CH1</button>
    <button id="btnEq" class="sec on">Studio EQ</button>
  </div>

  <div class="meter-row"><span class="m-lbl">CH1 MIC</span><div class="bar-bg"><div id="bar1" class="bar"></div></div></div>
  <div class="meter-row"><span class="m-lbl">CH2 REF</span><div class="bar-bg"><div id="bar2" class="bar"></div></div></div>
  <div class="meter-row"><span class="m-lbl">CH3 CAM</span><div class="bar-bg"><div id="bar3" class="bar"></div></div></div>
  <div class="meter-row"><span class="m-lbl" id="nrLbl">NR 0 dB</span><div class="bar-bg"><div id="barNr" class="bar nr"></div></div></div>

  <div class="grid">
    <div class="ctrl">
      <label><span>NOISE CANCEL</span><span id="nrModeVal">STUDIO</span></label>
      <select id="nrMode">
        <option value="0">Off (Raw)</option>
        <option value="1">Natural (-18 dB)</option>
        <option value="2" selected>Studio MMSE-LSA (-30 dB)</option>
      </select>
    </div>
    <div class="ctrl">
      <label><span>PREAMP BOOST</span><span id="gainVal">+0 dB</span></label>
      <input id="gain" type="range" min="0" max="36" step="1" value="0" />
    </div>
  </div>
  <div class="ctrl" style="margin-top:12px;">
    <label><span>OUTPUT DEVICE (PICK VB-CABLE FOR DISCORD / ZOOM)</span></label>
    <select id="outDev"><option value="">System Default Output</option></select>
  </div>
</div>
<script>
const statusEl=document.getElementById('status'),btnStart=document.getElementById('btnStart'),btnRec=document.getElementById('btnRec');
const btnSwap=document.getElementById('btnSwap'),btnEq=document.getElementById('btnEq'),nrModeEl=document.getElementById('nrMode');
const gainEl=document.getElementById('gain'),gainVal=document.getElementById('gainVal'),nrModeVal=document.getElementById('nrModeVal');
const outDevEl=document.getElementById('outDev'),nrLbl=document.getElementById('nrLbl');
const bar1=document.getElementById('bar1'),bar2=document.getElementById('bar2'),bar3=document.getElementById('bar3'),barNr=document.getElementById('barNr');

let ws=null,actx=null,audioEl=null,destNode=null,nextTime=0,recording=false,recChunks=[],recRate=48000;
let voiceCh=0,studioEq=true,curChannels=2;

gainEl.oninput=()=>{gainVal.textContent='+'+gainEl.value+' dB';};
nrModeEl.onchange=()=>{nrModeVal.textContent=['OFF','NATURAL','STUDIO'][+nrModeEl.value];};
btnSwap.onclick=()=>{voiceCh=(voiceCh+1)%Math.max(1,curChannels); btnSwap.textContent='Voice: CH'+(voiceCh+1);};
btnEq.onclick=()=>{studioEq=!studioEq; btnEq.classList.toggle('on',studioEq);};

async function populateOutputs(){
  if(!navigator.mediaDevices||!navigator.mediaDevices.enumerateDevices) return;
  const devs=await navigator.mediaDevices.enumerateDevices();
  outDevEl.innerHTML='<option value="">System Default Output</option>';
  devs.filter(d=>d.kind==='audiooutput').forEach(d=>{
    const o=document.createElement('option'); o.value=d.deviceId; o.textContent=d.label||'Audio Output';
    if((d.label||'').toLowerCase().includes('cable input')) o.selected=true;
    outDevEl.appendChild(o);
  });
}
populateOutputs();
outDevEl.onchange=()=>{ if(audioEl&&audioEl.setSinkId) audioEl.setSinkId(outDevEl.value).catch(()=>{}); };

const N=512,HOP=256,BINS=257;
const win=new Float32Array(N),bitRev=new Int32Array(N),twC=new Float32Array(N/2),twS=new Float32Array(N/2);
for(let i=0;i<N;i++){ win[i]=Math.sqrt(0.5*(1-Math.cos(2*Math.PI*i/N))); let x=i,r=0; for(let b=0;b<9;b++){r=(r<<1)|(x&1);x>>=1;} bitRev[i]=r; }
for(let k=0;k<N/2;k++){ const a=-2*Math.PI*k/N; twC[k]=Math.cos(a); twS[k]=Math.sin(a); }
function fft(re,im,inv){
  for(let i=0;i<N;i++){const j=bitRev[i]; if(j>i){let t=re[i];re[i]=re[j];re[j]=t; t=im[i];im[i]=im[j];im[j]=t;}}
  const s=inv?-1:1;
  for(let len=2;len<=N;len<<=1){
    const h=len>>1,st=N/len;
    for(let i=0;i<N;i+=len){
      for(let j=0,idx=0;j<h;j++,idx+=st){
        const wr=twC[idx],wi=twS[idx]*s,uR=re[i+j],uI=im[i+j];
        const vR=re[i+j+h]*wr-im[i+j+h]*wi,vI=re[i+j+h]*wi+im[i+j+h]*wr;
        re[i+j]=uR+vR; im[i+j]=uI+vI; re[i+j+h]=uR-vR; im[i+j+h]=uI-vI;
      }
    }
  }
  if(inv){const iv=1/N; for(let i=0;i<N;i++){re[i]*=iv; im[i]*=iv;}}
}
function fastE1(v){
  if(v<1e-4) return 8.6;
  if(v<1) return -Math.log(v)-0.57721566+v*(0.999992+v*(-0.24991+v*(0.0552-0.00976*v)));
  if(v<12) return (Math.exp(-v)/v)*(v*v+2.334733*v+0.250621)/(v*v+3.330657*v+1.681534);
  return 0;
}

const in0=new Float32Array(N),inAux=new Float32Array(N),ola=new Float32Array(HOP);
const re0=new Float32Array(N),im0=new Float32Array(N),reA=new Float32Array(N),imA=new Float32Array(N);
const nPsd=new Float32Array(BINS).fill(1e-6),prevP=new Float32Array(BINS).fill(1e-6);
const p0S=new Float32Array(BINS).fill(1e-6),pAS=new Float32Array(BINS).fill(1e-6);
const gBins=new Float32Array(BINS).fill(1);
let inFill=0,fCount=0,nrDbSmooth=0;
let outQ=new Float32Array(2048),qRead=0,qCount=0;

function enhanceFrame(c0,cAux,hasAux,mode){
  const out=new Float32Array(c0.length);
  const gLin=Math.pow(10, +gainEl.value/20);
  if(mode===0){
    nrDbSmooth*=0.8;
    for(let i=0;i<c0.length;i++){
      const x=c0[i]*gLin; out[i]=Math.abs(x)<=0.78?x:Math.sign(x)*(0.78+0.19*Math.tanh((Math.abs(x)-0.78)/0.22));
    }
    return out;
  }
  const minG=mode===2?0.032:0.125,aggr=mode===2?1.35:0.95;
  for(let i=0;i<c0.length;i++){
    in0[HOP+inFill]=c0[i]*gLin;
    inAux[HOP+inFill]=hasAux?cAux[i]*gLin:0;
    inFill++;
    if(inFill===HOP){
      fCount++;
      for(let n=0;n<N;n++){re0[n]=in0[n]*win[n]; im0[n]=0; if(hasAux){reA[n]=inAux[n]*win[n]; imA[n]=0;}}
      fft(re0,im0,false); if(hasAux) fft(reA,imA,false);
      let inE=1e-9,outE=1e-9;
      for(let k=0;k<BINS;k++){
        const p0=re0[k]*re0[k]+im0[k]*im0[k]; inE+=p0;
        p0S[k]=0.78*p0S[k]+0.22*p0;
        let spBoost=0;
        if(hasAux){
          const pA=reA[k]*reA[k]+imA[k]*imA[k]; pAS[k]=0.78*pAS[k]+0.22*pA;
          const pld=(p0S[k]-pAS[k])/(p0S[k]+pAS[k]+1e-9);
          spBoost=pld>0.18?1.7*pld:(pld<-0.05?-1.3*Math.abs(pld):0);
        }
        if(fCount<=10) nPsd[k]=(nPsd[k]*(fCount-1)+p0)/fCount;
        const ne=Math.max(nPsd[k]*aggr,1e-10);
        const post=Math.min(1000,Math.max(0.01,p0/ne));
        const prior=Math.min(200,Math.max(0.003,0.96*(prevP[k]/ne)+0.04*Math.max(post-1,0)));
        const spp=1/(1+Math.exp(-2.2*(Math.log(1+prior*2.5)-0.85+spBoost)));
        const aN=0.82+0.175*spp; nPsd[k]=aN*nPsd[k]+(1-aN)*p0;
        const vk=(prior/(1+prior))*post;
        const lsa=(prior/(1+prior))*Math.exp(0.5*fastE1(vk));
        gBins[k]=Math.min(1,Math.max(minG,spp*lsa+(1-spp)*minG));
      }
      for(let k=0;k<BINS;k++){
        const g=k>0&&k<BINS-1?(0.2*gBins[k-1]+0.6*gBins[k]+0.2*gBins[k+1]):gBins[k];
        let eq=1;
        if(studioEq){ const f=k*(recRate/N); if(f>2200&&f<4800) eq=1.28; else if(f<80) eq=0.1; }
        const gE=g*eq;
        prevP[k]=(re0[k]*g)*(re0[k]*g)+(im0[k]*g)*(im0[k]*g); outE+=prevP[k];
        re0[k]*=gE; im0[k]*=gE;
        if(k>0&&k<N/2){re0[N-k]=re0[k]; im0[N-k]=-im0[k];}
      }
      const nrNow=Math.min(32,Math.max(0,10*Math.log10(Math.max(1,inE/outE))));
      nrDbSmooth=0.85*nrDbSmooth+0.15*nrNow;
      fft(re0,im0,true);
      let wIdx=(qRead+qCount)%outQ.length;
      for(let n=0;n<HOP;n++){
        const s=re0[n]*win[n]+ola[n]; ola[n]=re0[HOP+n]*win[HOP+n];
        if(qCount<outQ.length){ outQ[wIdx]=s; wIdx=(wIdx+1)%outQ.length; qCount++; }
      }
      in0.copyWithin(0,HOP); inAux.copyWithin(0,HOP); inFill=0;
    }
    let x=0;
    if(qCount>0){ x=outQ[qRead]; qRead=(qRead+1)%outQ.length; qCount--; }
    out[i]=Math.abs(x)<=0.78?x:Math.sign(x)*(0.78+0.19*Math.tanh((Math.abs(x)-0.78)/0.22));
  }
  return out;
}

btnStart.onclick=()=>{
  if(ws){ws.close();ws=null;btnStart.textContent='Listen Live';statusEl.textContent='IDLE';return;}
  actx=new (window.AudioContext||window.webkitAudioContext)({latencyHint:'interactive'});
  destNode=actx.createMediaStreamDestination();
  audioEl=new Audio(); audioEl.srcObject=destNode.stream; audioEl.autoplay=true;
  if(outDevEl.value && audioEl.setSinkId) audioEl.setSinkId(outDevEl.value).catch(()=>{});
  audioEl.play().catch(()=>{});
  nextTime=actx.currentTime+0.04;
  ws=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/ws');
  ws.binaryType='arraybuffer';
  ws.onopen=()=>{statusEl.textContent='LIVE';statusEl.style.color='#22E58B';btnStart.textContent='Stop';};
  ws.onclose=()=>{statusEl.textContent='IDLE';statusEl.style.color='#38BDF8';btnStart.textContent='Listen Live';ws=null;};
  ws.onmessage=(ev)=>{
    const dv=new DataView(ev.data);
    const sr=dv.getUint32(0,true),ch=dv.getUint8(4),fmt=dv.getUint8(5),nbs=dv.getUint16(6,true);
    recRate=sr; curChannels=ch; if(voiceCh>=ch){voiceCh=0; btnSwap.textContent='Voice: CH1';}
    const chArr=Array.from({length:ch},()=>new Float32Array(nbs));
    let off=12;
    for(let i=0;i<nbs;i++){
      for(let c=0;c<ch;c++){
        let v=0;
        if(fmt===1){v=dv.getInt16(off,true)/32768; off+=2;}
        else if(fmt===2){const b0=dv.getUint8(off),b1=dv.getUint8(off+1),b2=dv.getInt8(off+2); v=((b2<<16)|(b1<<8)|b0)/8388608; off+=3;}
        else{v=dv.getFloat32(off,true); off+=4;}
        chArr[c][i]=v;
      }
    }
    let pk=[0,0,0];
    for(let c=0;c<Math.min(3,ch);c++) for(let i=0;i<nbs;i++) pk[c]=Math.max(pk[c],Math.abs(chArr[c][i]));
    bar1.style.width=Math.min(100,pk[0]*140)+'%';
    bar2.style.width=Math.min(100,pk[1]*140)+'%';
    bar3.style.width=Math.min(100,pk[2]*140)+'%';

    const prim=chArr[voiceCh];
    let aux=null;
    if(ch>=2){
      const auxIdx=voiceCh===0?1:0;
      aux=chArr[auxIdx];
      if(ch>=3 && pk[2]>pk[auxIdx]*1.15) aux=chArr[2];
    }
    const clean=enhanceFrame(prim,aux,aux!==null,+nrModeEl.value);
    nrLbl.textContent='NR -'+Math.round(nrDbSmooth)+' dB';
    barNr.style.width=Math.min(100,nrDbSmooth*3.3)+'%';
    if(recording) recChunks.push(clean);

    const buf=actx.createBuffer(1,nbs,sr);
    buf.getChannelData(0).set(clean);
    const src=actx.createBufferSource(); src.buffer=buf; src.connect(destNode);
    const now=actx.currentTime;
    if(nextTime<now+0.008||nextTime>now+0.12) nextTime=now+0.025;
    src.start(nextTime); nextTime+=nbs/sr;
  };
};

btnRec.onclick=()=>{
  if(!recording){recChunks=[];recording=true;btnRec.textContent='Stop WAV';btnRec.classList.add('on');}
  else{
    recording=false;btnRec.textContent='Rec WAV';btnRec.classList.remove('on');
    let total=0; recChunks.forEach(c=>total+=c.length);
    const wav=new ArrayBuffer(44+total*2),dv=new DataView(wav);
    const w=(o,s)=>{for(let i=0;i<s.length;i++)dv.setUint8(o+i,s.charCodeAt(i));};
    w(0,'RIFF'); dv.setUint32(4,36+total*2,true); w(8,'WAVEfmt '); dv.setUint32(16,16,true);
    dv.setUint16(20,1,true); dv.setUint16(22,1,true); dv.setUint32(24,recRate,true);
    dv.setUint32(28,recRate*2,true); dv.setUint16(32,2,true); dv.setUint16(34,16,true);
    w(36,'data'); dv.setUint32(40,total*2,true);
    let idx=44;
    for(const ch of recChunks) for(let i=0;i<ch.length;i++){dv.setInt16(idx,Math.max(-1,Math.min(1,ch[i]))*32767,true); idx+=2;}
    const a=document.createElement('a'); a.href=URL.createObjectURL(new Blob([wav],{type:'audio/wav'}));
    a.download='nomic_studio.wav'; a.click();
  }
};
</script>
</body>
</html>
""".trimIndent()
    }
}
