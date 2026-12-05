// The offline graph runs continuously. Only finished PCM is partitioned.
importScripts('pcm-codecs.js');
const LIMITER_CEILING_LIN = Math.pow(10,-1/20);
const clamp = (v,min,max)=>Math.max(min,Math.min(v,max));
let job, encoder, compressed, parts=[];
onmessage=async({data})=>{
  try {
    if (!job) {
      job={...data,offset:0};
      if (![1,2].includes(job.n)||!Number.isSafeInteger(job.frames)||job.frames<=0) throw Error('Invalid PCM');
      if(['opus','aac'].includes(job.fmt)){importScripts('export-compressed.js');compressed=await compressedEncoder(job,parts);}
      if(job.fmt==='mp3') {
        importScripts('lame.all.js');
        encoder=new lamejs.Mp3Encoder(job.n,job.sr,job.kbps);
      }
    } else {
      const {channels,id}=data;
      if(id!==job.id) return;
      const length=channels[0].length;
      const buf={length,sampleRate:job.sr,numberOfChannels:job.n,getChannelData:c=>channels[c]};
      if(compressed)await compressed.append(channels,job.offset);
      else if(job.fmt==='flac') parts.push(FlacJsEncoder.encodeFLAC(buf,job));
      else if(job.fmt==='mp3'){
        const pcm=channels.map(ch=>Int16Array.from(ch,v=>{
          const s=clamp(v,-LIMITER_CEILING_LIN,LIMITER_CEILING_LIN);
          return s*(s<0?32768:32767);
        }));
        for(let i=0;i<length;i+=9216)parts.push(encoder.encodeBuffer(...pcm.map(c=>c.subarray(i,i+9216))));
      } else parts.push(pcmWav(buf,job.fmt==='wav24'?24:16,job.title,job));
      job.offset+=length;
    }
    if(job.offset===job.frames){
      if(compressed)await compressed.finish();
      if(encoder)parts.push(encoder.flush());
      if(job.fmt==='wav24' && job.n*job.frames%2)parts.push(new Uint8Array(1));
      const type={flac:'audio/flac',mp3:'audio/mpeg',opus:'audio/ogg',aac:'audio/mp4'}[job.fmt]||'audio/wav';
      postMessage({id:job.id,blob:new Blob(parts,{type})});close();
    } else postMessage({id:job.id,offset:job.offset});
  } catch(e){postMessage({id:data.id,error:'Encoding failed: '+e.message});close();}
};
