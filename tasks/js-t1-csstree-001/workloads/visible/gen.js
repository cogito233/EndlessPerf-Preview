'use strict';
// Shared generator (copied into every workload dir): seeded RNG and a framework-like stylesheet generator
// (rules with compound selectors, declarations, media queries, keyframes, comments, multi-line formatting).
function rng(seed){return function(){seed|=0;seed=seed+0x6D2B79F5|0;let t=Math.imul(seed^seed>>>15,1|seed);t=t+Math.imul(t^t>>>7,61|t)^t;return((t^t>>>14)>>>0)/4294967296;}}
const props=['color','margin','padding','background','border','display','font-size','line-height','width','height','transform','transition','box-shadow','z-index','opacity'];
function value(p,r,i){
  switch(p){
    case 'color': return '#'+((i*2654435761>>>8)&0xffffff).toString(16).padStart(6,'0');
    case 'margin': case 'padding': return `${i%9}px ${i%5}px ${(i*3)%7}px`;
    case 'background': return `url("img/bg-${i%97}.png") no-repeat ${i%50}% center`;
    case 'border': return `${1+i%3}px solid rgba(${i%255},${(i*7)%255},${(i*13)%255},.${i%9})`;
    case 'display': return ['block','flex','inline-block','none','grid'][i%5];
    case 'transform': return `translate(${i%40}px,${-(i%30)}px) rotate(${i%360}deg)`;
    case 'transition': return `opacity .${1+i%8}s ease-in-out,transform ${i%3}s linear`;
    case 'box-shadow': return `0 ${i%6}px ${i%12}px rgba(0,0,0,.${1+i%8})`;
    case 'z-index': return String(i%100);
    case 'opacity': return '.'+(i%10);
    default: return `${(i%40)/4}em`;
  }
}
function stylesheet(r, nRules, opts){
  opts=opts||{}; const nl=opts.oneLine?'':'\n', ind=opts.oneLine?'':'  ';
  let css='';
  for(let i=0;i<nRules;i++){
    const k=r();
    if(opts.comments&&k<0.05) css+=`/* block ${i} */`+nl;
    const sel=`.c-${i%997}${r()<0.3?':hover':''} > .item-${i}${r()<0.4?`, #id${i} .x[data-k="${i%13}"]`:''}`;
    let body=''; const nd=1+Math.floor(r()*5);
    for(let d=0;d<nd;d++){ const p=props[Math.floor(r()*props.length)]; body+=`${ind}${p}: ${value(p,r,i+d)}${r()<0.05?' !important':''};`+nl; }
    let rule=`${sel} {${nl}${body}}${nl}`;
    if(k>0.9) rule=`@media (max-width: ${300+i%900}px) {${nl}${rule}}${nl}`;
    else if(k>0.885) rule+=`@keyframes k${i} {${nl}from { opacity: 0 }${nl}to { opacity: 1 }${nl}}${nl}`;
    css+=rule;
  }
  return css;
}
module.exports={rng,stylesheet};
