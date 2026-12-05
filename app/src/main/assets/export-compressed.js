// One Opus packet per Ogg page. Granules use the mandatory 48 kHz Ogg clock.
function opusPage(packet,serial,seq,granule,flags) {
  const count=Math.floor(packet.length/255)+1;
  if(count>255)throw Error('Opus packet exceeds page size');
  const page=new Uint8Array(27+count+packet.length), v=new DataView(page.buffer);
  page.set([79,103,103,83,0,flags]); v.setUint32(6,granule>>>0,true);
  v.setUint32(10,Math.floor(granule/4294967296),true);
  v.setUint32(14,serial,true);v.setUint32(18,seq,true);page[26]=count;
  page.fill(255,27,27+count-1);page[26+count]=packet.length%255;page.set(packet,27+count);
  let crc=0;
  for(const byte of page){crc^=byte<<24;for(let i=0;i<8;i++)crc=(crc<<1)^((crc<0)?0x04c11db7:0);}
  v.setUint32(22,crc>>>0,true);return page;
}
async function compressedEncoder(job,parts){
  const opus=job.fmt==='opus';
  const cfg={codec:opus?'opus':'mp4a.40.2',sampleRate:job.sr,numberOfChannels:job.n,bitrate:job.kbps*1000};
  if(!self.AudioEncoder || !(await AudioEncoder.isConfigSupported(cfg)).supported)
    throw Error('Codec unavailable at selected settings');
  let mux,fail,pending,seq=0,granule=0,skip=0;
  const serial=crypto.getRandomValues(new Uint32Array(1))[0];
  if(!opus){
    importScripts('vendor/mp4-muxer.js');
    mux=new Mp4Muxer.Muxer({target:new Mp4Muxer.ArrayBufferTarget(),audio:{codec:'aac',numberOfChannels:job.n,sampleRate:job.sr},fastStart:'in-memory',firstTimestampBehavior:'offset'});
  }
  const enc=new AudioEncoder({error:e=>{fail=e;},output:(chunk,meta)=>{
    try{
      if(mux){mux.addAudioChunk(chunk,meta);return;}
      if(!seq){
        const head=new Uint8Array(meta?.decoderConfig?.description || []);
        if(head.length<19 || new TextDecoder().decode(head.subarray(0,8))!=='OpusHead')throw Error('Missing Opus stream header');
        skip=head[10]+256*head[11]; parts.push(opusPage(head,serial,seq++,0,2));
        const tags=new Uint8Array(16);tags.set(new TextEncoder().encode('OpusTags'));parts.push(opusPage(tags,serial,seq++,0,0));
      }
      if(pending)parts.push(opusPage(pending,serial,seq++,granule,0));
      pending=new Uint8Array(chunk.byteLength);chunk.copyTo(pending);
      granule+=Math.round(chunk.duration*0.048);
    }catch(e){fail=e;}
  }});
  enc.configure(cfg);
  return {
    async append(ch,offset){
      if(fail)throw fail;
      const len=ch[0].length, planar=new Float32Array(len*ch.length);
      ch.forEach((data,c)=>planar.set(data,c*len));
      const ad=new AudioData({format:'f32-planar',data:planar,numberOfFrames:len,numberOfChannels:job.n,sampleRate:job.sr,timestamp:Math.round(offset*1e6/job.sr)});
      try{enc.encode(ad);}finally{ad.close();}
      if(enc.encodeQueueSize>2) await new Promise((resolve,reject)=>{
        const timer=setTimeout(()=>{enc.ondequeue=null;reject(Error('Encoder stalled'));},10000);
        enc.ondequeue=()=>{clearTimeout(timer);enc.ondequeue=null;resolve();};
      });
    },
    async finish(){
      try{
        await enc.flush();if(fail)throw fail;
        if(mux){mux.finalize();parts.push(mux.target.buffer);}
        else{if(!pending)throw Error('Empty Opus stream');parts.push(opusPage(pending,serial,seq,Math.round(job.frames*48000/job.sr)+skip,4));}
      }finally{if(enc.state!=='closed')enc.close();}
    }
  };
}
