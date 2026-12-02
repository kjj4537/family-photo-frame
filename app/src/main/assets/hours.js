(function(){
  'use strict';
  function el(id){return document.getElementById(id);}
  function elem(tag,text){var n=document.createElement(tag);if(text)n.textContent=text;return n;}
  function pad(n){return (n<10?'0':'')+n;}
  function clock(m){return pad(Math.floor(m/60))+':'+pad(m%60);}
  function minute(t){var m=/^([01]\d|2[0-3]):([0-5]\d)$/.exec(t);if(!m)throw Error('시작과 종료 시간을 입력해 주세요.');return +m[1]*60+(+m[2]);}
  function info(){return JSON.parse(Frame.hoursInfo());}
  function period(host,label,value,dated){
    var row=elem('div');row.className=dated?'dateLine':'hoursRow';host.appendChild(row);
    if(dated)row.appendChild(elem('strong',label));
    var check=elem('input');check.type='checkbox';check.checked=!!value;
    var on=elem('label');on.className='checkRow';on.appendChild(check);on.appendChild(document.createTextNode(dated?'재생':label));row.appendChild(on);
    var inputs=[];
    ['시작','종료'].forEach(function(t,i){
      var input=elem('input');input.type='time';input.step='60';input.value=clock(value?value[i]:(i?1080:480));
      input.setAttribute('aria-label',label+' '+t);inputs.push(input);
      if(i)row.appendChild(elem('span','–'));row.appendChild(input);
    });
    var state=elem('span','휴무');row.appendChild(state);
    function draw(){inputs.forEach(function(n){n.disabled=!check.checked;});state.hidden=check.checked;}
    check.onchange=draw;draw();
    return {node:row,range:function(){return check.checked?[minute(inputs[0].value),minute(inputs[1].value)]:null;}};
  }
  var weeks=[],dates={};
  function dateRow(d,value){
    var entry=period(el('dateRows'),d,value,true);dates[d]=entry;
    var del=elem('button','삭제');del.type='button';del.className='removeDay';del.setAttribute('aria-label',d+' 삭제');
    del.onclick=function(){entry.node.parentNode.removeChild(entry.node);delete dates[d];};entry.node.appendChild(del);
  }
  function fields(){el('hoursFields').hidden=!el('hoursEnabled').checked;}
  function open(){
    var data=info();Frame.editHours(true);el('hoursEnabled').checked=data.enabled;
    el('showLocked').checked=data.showLocked;weeks=[];dates={};
    el('weeklyRows').textContent='';el('dateRows').textContent='';
    ['월요일','화요일','수요일','목요일','금요일','토요일','일요일'].forEach(function(s,i){weeks.push(period(el('weeklyRows'),s,data.week[i],false));});
    Object.keys(data.dates).sort().forEach(function(d){dateRow(d,data.dates[d]);});
    el('newDate').value='';el('hoursError').textContent='';el('alarmAccess').hidden=data.exact;
    fields();el('hoursEditor').hidden=false;el('hoursEditor').scrollTop=0;el('hoursEnabled').focus();
  }
  function close(){el('hoursEditor').hidden=true;Frame.editHours(false);}
  el('hoursOpen').onclick=open;el('standbyEdit').onclick=open;el('hoursEnabled').onchange=fields;
  el('addDate').onclick=function(){
    var d=el('newDate').value;
    if(!/^\d{4}-\d{2}-\d{2}$/.test(d)){el('hoursError').textContent='추가할 날짜를 선택해 주세요.';return;}
    if(!dates[d])dateRow(d,null);
    el('newDate').value='';el('hoursError').textContent='';
  };
  el('hoursCancel').onclick=close;
  el('hoursSave').onclick=function(){
    try {
      var overrides={};Object.keys(dates).forEach(function(d){overrides[d]=dates[d].range();});
      var error=Frame.saveHours(JSON.stringify({enabled:el('hoursEnabled').checked,showLocked:el('showLocked').checked,
        week:weeks.map(function(w){return w.range();}),dates:overrides}));
      if(error)throw Error(error);
      close();window.hoursRefresh();
    }catch(e){el('hoursError').textContent=e.message;}
  };
  el('openAlarm').onclick=function(){Frame.alarmPermission();};
  window.hoursBack=function(){if(el('hoursEditor').hidden)return false;close();return true;};
  window.hoursRefresh=function(){
    var data=info();
    el('alarmAccess').hidden=data.exact;
    if(data.next){
      var d=new Date(data.next);
      el('nextWake').textContent='다음 재생 '+(d.getMonth()+1)+'월 '+d.getDate()+'일 '+clock(d.getHours()*60+d.getMinutes());
    }else el('nextWake').textContent='예정된 재생 시간이 없습니다.';
  };
})();
