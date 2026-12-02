(function (root) {
  'use strict';
  function shuffled(items) {
    for (var i=items.length-1;i>0;i--) {
      var j=Math.floor(Math.random()*(i+1)), t=items[i];items[i]=items[j];items[j]=t;
    }
    return items;
  }
  function ShuffleBag() {
    this.rows=Object.create(null);this.seen=Object.create(null);this.left=[];this.last=null;this.count=0;
  }
  ShuffleBag.prototype.replace=function(items){
    var rows=Object.create(null), seen=Object.create(null), left=[];
    for(var i=0;i<items.length;i++){
      var row=items[i], id=row[0];
      if(rows[id])continue;
      rows[id]=row;
      if(this.seen[id])seen[id]=true;else left.push(id);
    }
    this.rows=rows;this.seen=seen;this.count=Object.keys(rows).length;this.left=shuffled(left);
  };
  ShuffleBag.prototype.take=function(displayed){
    if(!this.count)return null;
    var avoid=displayed==null?this.last:displayed;
    if(this.count>1 && this.left.length===1 && this.left[0]===avoid)this.left=[];
    if(!this.left.length){this.seen=Object.create(null);this.left=shuffled(Object.keys(this.rows));}
    var last=this.left.length-1;
    if(last>0 && this.left[last]===avoid){
      var j=Math.floor(Math.random()*last),t=this.left[j];this.left[j]=this.left[last];this.left[last]=t;
    }
    var id=this.left.pop();this.seen[id]=true;this.last=id;return this.rows[id];
  };
  root.ShuffleBag=ShuffleBag;
})(typeof module==='object'?module.exports:window);
