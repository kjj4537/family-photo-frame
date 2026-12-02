(function(){
  'use strict';
  function el(id){return document.getElementById(id);}
  var sleeping=Frame.isResting(), booted=false, editingConnection=false;
  var requests={},serial=0,scanId=0,scanBusy=false;
  var bag=new ShuffleBag(), savedLink='', savedHost='', savedPassword=false, origin='online', seconds=15;
  var stage=false,visible=true,paused=false,controls=false,epoch=0,loading=false,buffer=null;
  var shown=null,advance=false,timer=0,hideTimer=0,retryTimer=0,lastCheck=0,badImages=0;
  function request(op,args,track){
    var id=++serial;
    if(track)scanId=id;
    return new Promise(function(resolve,reject){
      requests[id]={resolve:resolve,reject:reject};
      try{Frame.call(id,op,JSON.stringify(args||{}));}
      catch(e){delete requests[id];reject({kind:'device',message:'설치된 사진 액자 앱에서 열어 주세요.'});}
    });
  }
  window.frameItems=function(id,batch){
    var req=requests[id];if(!req)return;
    if(!req.items)req.items=[];
    for(var i=0;i<batch.length;i++)req.items.push(batch[i]);
  };
  window.frameReply=function(id,ok,payload){
    var req=requests[id];if(!req)return;
    if(ok&&req.items)payload.items=req.items;
    delete requests[id];if(ok)req.resolve(payload);else req.reject(payload);
  };
  window.frameProgress=function(id,n){
    if(id===scanId && !stage) msg('사진 '+n.toLocaleString()+'장을 확인했습니다…');
  };
  function msg(text,error){el('notice').textContent=text||'';el('notice').className=error?'notice error':'notice';}
  function busy(yes){
    scanBusy=yes;el('connect').disabled=yes;el('connect').textContent=yes?'사진 목록 확인 중…':(savedLink?'연결 정보 저장':'연결하고 재생');
  }
  function configure(link,locked,host){
    savedHost=host||'';el('certificateHost').value=savedHost;
    savedLink=link||'';savedPassword=!!locked;el('link').value=savedLink;
    el('password').value='';el('clearPassword').checked=false;passwordFields();
    el('connect').textContent=savedLink?'연결 정보 저장':'연결하고 재생';
    el('savedActions').hidden=!savedLink;
  }
  function passwordFields(){
    var reuse=savedPassword && el('link').value.trim()===savedLink && el('certificateHost').value.trim().toLowerCase()===savedHost;
    el('clearPasswordRow').hidden=!reuse;
    if(!reuse)el('clearPassword').checked=false;
    el('password').disabled=el('clearPassword').checked;
    if(el('password').disabled)el('password').value='';
    el('password').placeholder=reuse?'비워 두면 저장된 암호를 사용합니다':'공유 앨범의 암호';
  }
  el('link').oninput=passwordFields;el('certificateHost').oninput=passwordFields;el('clearPassword').onchange=passwordFields;
  function editing(on){
    editingConnection=on;Frame.editConnection(on);
  }
  function openSettings(){
    editing(true);configure(savedLink,savedPassword,savedHost);modeScreen(false);msg('');
  }
  function returnToFrame(){
    editing(false);modeScreen(!sleeping && !!savedLink);
    if(!sleeping && savedLink){if(bag.count)start();else refresh(true);}
  }
  function counts(){el('count').textContent=(origin==='cache'?'저장된 사진 ':'전체 사진 ')+bag.count.toLocaleString()+'장';}
  function toolbar(on){
    controls=on;el('toolbar').hidden=!on;clearTimeout(hideTimer);
    if(on && !paused && shown)hideTimer=setTimeout(function(){toolbar(false);},5500);
  }
  function modeScreen(on){
    on=on&&!sleeping;
    stage=on;el('stage').hidden=!on;el('setup').hidden=on||(sleeping&&!editingConnection);
    el('standby').hidden=!sleeping||editingConnection;
    Frame.playing(on);clearTimeout(timer);timer=0;
    if(!on){toolbar(false);clearTimeout(retryTimer);el('resume').hidden=!savedLink;}
  }
  function resetPlayer(){
    epoch++;loading=false;buffer=null;shown=null;badImages=0;advance=false;
    clearTimeout(timer);clearTimeout(retryTimer);clearTimeout(hideTimer);
    el('picture').removeAttribute('src');el('picture').hidden=true;
    el('waiting').textContent='사진을 준비하고 있습니다…';el('waiting').hidden=false;
    paused=false;el('pause').textContent='일시정지';
  }
  function empty(message){
    resetPlayer();bag=new ShuffleBag();origin='cache';
    var text=message||'앨범에 사진이 없습니다. 백업 폴더와 파일 유형을 확인해 주세요.';
    if(savedLink && !sleeping && !editingConnection){
      modeScreen(true);el('waiting').textContent=text;counts();toolbar(true);
    }else{modeScreen(false);msg(text,true);}
  }
  function setRows(rows,which){
    origin=which;bag.replace(rows);counts();el('resume').hidden=!savedLink;
    if(buffer && !bag.rows[buffer.id])buffer=null;
    if(shown && !bag.rows[shown]){shown=null;el('picture').hidden=true;el('picture').removeAttribute('src');}
    if(!bag.count){empty(which==='cache'?'저장된 사진이 아직 없습니다. NAS에 연결한 뒤 재생해 주세요.':'선택한 앨범에 사진이 없습니다. 백업 폴더와 파일 유형을 확인해 주세요.');return;}
    if(stage && !shown)advanceNow();
  }
  function start(){
    if(editingConnection||sleeping||!bag.count)return;modeScreen(true);toolbar(false);
    if(shown){schedule();prefetch();}else advanceNow();
  }
  function schedule(){
    clearTimeout(timer);timer=0;
    if(stage&&visible&&!paused&&shown)timer=setTimeout(advanceNow,seconds*1000);
  }
  function showReady(){
    if(!buffer||!stage||!visible)return;
    var pic=buffer;buffer=null;advance=false;shown=pic.id;
    el('picture').src=pic.image.src;el('picture').hidden=false;el('waiting').hidden=true;
    schedule();prefetch();
  }
  function advanceNow(){
    if(!stage||!visible)return;
    clearTimeout(timer);timer=0;advance=true;
    if(buffer)showReady();else prefetch();
  }
  function retrySoon(){
    clearTimeout(retryTimer);
    if(stage&&visible)retryTimer=setTimeout(function(){badImages=0;prefetch();},8000);
  }
  function offline(e,stamp){
    return request('cache').then(function(r){
      if(epoch!==stamp)return;
      loading=false;
      if(!r.items.length){empty(e.message);return;}
      setRows(r.items,'cache');
      if(stage)prefetch();
    },function(err){if(epoch===stamp){loading=false;empty(err.message);}});
  }
  function photoFail(e,stamp){
    if(epoch!==stamp)return;
    if(e.kind==='access'){loading=false;buffer=null;refresh(true);return;}
    if(e.kind==='network' || e.kind==='link'){offline(e,stamp);return;}
    loading=false;
    if(++badImages>=Math.min(10,bag.count)){
      if(!shown){el('waiting').textContent='미리보기를 준비하지 못했습니다. 잠시 후 다른 사진을 확인합니다.';toolbar(true);}
      retrySoon();
    }else{clearTimeout(retryTimer);retryTimer=setTimeout(prefetch,120);}
  }
  function prefetch(){
    if(loading||buffer||!stage||!visible||!bag.count)return;
    var row=bag.take(shown),stamp=epoch;loading=true;
    request('image',{row:row}).then(function(r){
      if(stamp!==epoch)return;
      if(!bag.rows[r.id]){loading=false;prefetch();return;}
      var img=new Image();
      img.onload=function(){
        if(stamp!==epoch)return;
        loading=false;if(!bag.rows[r.id]){prefetch();return;}
        badImages=0;buffer={id:r.id,image:img};
        if(advance||!shown)showReady();
      };
      img.onerror=function(){photoFail({kind:'image',message:'이 사진을 열 수 없습니다.'},stamp);};
      img.src=r.src;
    },function(e){photoFail(e,stamp);});
  }
  function applyRemote(r,connecting){
    if(!editingConnection)configure(r.link,r.locked,r.certificateHost);setRows(r.items,'online');lastCheck=Date.now();
    if(r.items.length){
      msg('전체 사진 '+bag.count.toLocaleString()+'장을 연결했습니다.');
      if(connecting&&!editingConnection)start();else if(stage){if(!shown)advanceNow();else prefetch();}
    }
  }
  function refresh(playAfter){
    if(sleeping||scanBusy||!savedLink)return;
    busy(true);lastCheck=Date.now();
    if(!stage)msg('백업된 사진을 확인하고 있습니다…');
    request('refresh',{},true).then(function(r){
      busy(false);if(sleeping)return;applyRemote(r,playAfter && (!stage || !shown));
    },function(e){
      busy(false);if(sleeping)return;
      if(e.kind==='access'||e.kind==='missing'){empty(e.message);return;}
      var stamp=epoch;
      if(origin==='cache'&&bag.count){if(!stage && playAfter && !editingConnection)start();if(stage)prefetch();return;}
      request('cache').then(function(c){
        if(stamp!==epoch||sleeping)return;
        if(c.items.length){setRows(c.items,'cache');if(!stage && playAfter && !editingConnection)start();else if(stage)prefetch();}
        else if(!shown)empty(e.message);
        if(!stage)msg(e.message,true);
      },function(){if(!stage)msg(e.message,true);});
    });
  }
  el('albumForm').onsubmit=function(event){
    event.preventDefault();if(scanBusy||(sleeping&&!editingConnection))return;
    var link=el('link').value.trim(),pwd=el('password').value,host=el('certificateHost').value.trim().toLowerCase();
    if(!link)return;
    var reuse=link===savedLink && host===savedHost && !pwd && !el('clearPassword').checked;
    if(reuse && origin==='online' && bag.count){returnToFrame();return;}
    busy(true);msg('앨범을 열고 사진 목록을 확인하고 있습니다…');
    request('connect',{link:link,password:pwd,certificateHost:host,useSaved:reuse},true).then(function(r){
      busy(false);editing(false);resetPlayer();bag=new ShuffleBag();applyRemote(r,true);if(sleeping)modeScreen(false);
    },function(e){busy(false);msg(e.message,true);});
  };
  el('checkUpdate').onclick=function(){Frame.checkUpdate();};
  el('seconds').onchange=function(){
    seconds=Number(el('seconds').value);request('seconds',{value:seconds}).catch(function(e){msg(e.message,true);});schedule();
  };
  el('surface').onclick=function(){toolbar(!controls);};
  el('next').onclick=function(){advanceNow();toolbar(true);};
  el('pause').onclick=function(){paused=!paused;el('pause').textContent=paused?'재생':'일시정지';if(paused)advance=false;schedule();toolbar(true);};
  el('settings').onclick=openSettings;el('standbySettings').onclick=openSettings;
  el('resume').onclick=returnToFrame;
  el('guideToggle').onclick=function(){
    var open=el('guide').hidden;el('guide').hidden=!open;el('guideToggle').setAttribute('aria-expanded',String(open));el('chevron').textContent=open?'⌃':'⌄';
  };
  el('forget').onclick=function(){el('confirm').hidden=false;};
  el('cancelForget').onclick=function(){el('confirm').hidden=true;};
  el('confirmForget').onclick=function(){
    el('confirm').hidden=true;resetPlayer();busy(true);
    request('forget').then(function(){busy(false);editing(false);bag=new ShuffleBag();configure('',false);modeScreen(false);msg('이 태블릿의 연결을 해제했습니다.');},function(e){busy(false);msg(e.message,true);});
  };
  window.frameBack=function(){if(window.hoursBack())return;if(!el('confirm').hidden){el('confirm').hidden=true;return;}if(editingConnection && savedLink){returnToFrame();return;}Frame.exit();};
  window.frameVisible=function(on){
    visible=on;if(on)window.hoursRefresh();if(sleeping)return;if(!on){clearTimeout(timer);clearTimeout(hideTimer);return;}
    if(stage){if(advance || !shown)advanceNow();else{schedule();prefetch();}}
  };
  setInterval(function(){if(!sleeping && visible && stage && !scanBusy && Date.now()-lastCheck>=(origin==='cache'?60000:1800000))refresh(false);},30000);
  window.frameHoursChanged=function(rest,wake){
    var was=sleeping;
    sleeping=rest;
    if(sleeping) {
      if(!was || stage)resetPlayer();
      modeScreen(false);
      window.hoursRefresh();
      return;
    }
    el('standby').hidden=true;
    if(!stage)el('setup').hidden=false;
    if(booted && savedLink && !editingConnection && (was||wake)){
      modeScreen(true);
      if(bag.count)start();
      refresh(true);
    }
  };
  if(sleeping)window.frameHoursChanged(true,false);
  request('boot').then(function(r){
    booted=true;
    seconds=r.seconds||15;el('seconds').value=String(seconds);configure(r.link,r.locked,r.certificateHost);
    sleeping=Frame.isResting();
    if(sleeping)window.frameHoursChanged(true,false);
    if(!savedLink){modeScreen(false);return;}
    if(!sleeping)modeScreen(true);
    if(r.cache&&r.cache.length){setRows(r.cache,'cache');if(!sleeping)start();}
    if(!sleeping)refresh(true);
  },function(e){modeScreen(false);msg(e.message,true);});
})();
