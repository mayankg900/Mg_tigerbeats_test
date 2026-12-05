importScripts('verification.js');
const linToDb=v=>v<=1e-9?-120:20*Math.log10(v);
onmessage=({data:{id,sr,channels,loaded}})=>{
  try{
    const buf={sampleRate:sr,length:channels[0].length,numberOfChannels:channels.length,getChannelData:c=>channels[c]};
    // Lookahead writes at i-la after input i has already been consumed.
    if(!loaded || measureTruePeakDbTP(buf)>-1)applyTruePeakLimiterJS(buf,-1,true);
    const ceiling=10**(-1/20);
    for(const ch of channels)for(let i=0;i<ch.length;i++)
      ch[i]=Number.isFinite(ch[i])?Math.min(ceiling,Math.max(-ceiling,ch[i])):0;
    postMessage({id,sr,channels},channels.map(c=>c.buffer));
  }catch(e){postMessage({id,error:'Could not verify the rendered master.'});}
};
