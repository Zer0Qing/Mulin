// Package-owned manual workflows. Each external action goes through the same live tool gate.
const Workflow=(()=>{
  const read=()=>request("toolpkg_workflows",{op:"read"});
  const uid=()=>Date.now().toString(36)+"-"+Math.random().toString(36).slice(2,12);
  const array=value=>{
    const parsed=typeof value==="string"?JSON.parse(value):value;
    check(parsed==null || Array.isArray(parsed),"Expected an array");
    return parsed || [];
  };
  const fields=["name","description","enabled","nodes","connections"];
  const detail=(data,id)=>{
    const flow=data.flows.find(f=>f.id===id);
    check(flow,"Workflow not found");return flow;
  };
  const reference=value=>object(value) && (value.nodeId || value.ref || value.refNodeId);
  const dependencies=node=>[node.left,node.right,node.source,...array(node.others),...Object.values(node.actionConfig || {})]
    .map(reference).filter(Boolean);
  const validate=f=>{
    check(typeof f.name==="string" && f.name.trim() && typeof f.enabled==="boolean","Invalid workflow");
    const nodes=new Map();
    f.nodes=array(f.nodes); f.connections=array(f.connections);
    check(f.nodes.length<=48 && f.connections.length<=96,"Workflow too large");
    for(const node of f.nodes){
      check(object(node) && ["trigger","execute","condition","logic","extract"].includes(node.type),"Unsupported node");
      check(!node.jsCode && (!node.triggerType || node.triggerType==="manual"),"Only manual workflows with declared actions are supported");
      node.id??=uid();
      check(typeof node.id==="string" && node.id && !nodes.has(node.id),"Invalid or duplicate node ID");
      nodes.set(node.id,node);
    }
    const links=new Set();
    for(const edge of f.connections){
      check(object(edge) && nodes.has(edge.sourceNodeId) && nodes.has(edge.targetNodeId),"Unknown edge endpoint");
      edge.id??=uid();
      check(!links.has(edge.id),"Duplicate connection ID");links.add(edge.id);
    }
    const parents=new Map();
    for (const node of nodes.values()) {
      const ids = new Set([...dependencies(node),...f.connections
        .filter(edge=>edge.targetNodeId===node.id).map(edge=>edge.sourceNodeId)]);
      check([...ids].every(id=>nodes.has(id)),"Unknown node reference");
      parents.set(node.id,ids);
    }
    const pending=new Set(nodes.keys()),ordered=[];
    while(pending.size) {
      const next=[...pending].find(k=>![...parents.get(k)].some(id=>pending.has(id)));
      check(next,"Cyclic workflow");pending.delete(next);ordered.push(nodes.get(next));
    }
    f.nodeCount=f.nodes.length;f.connectionCount=f.connections.length;
    return {ordered,parents};
  };
  const save=(data,f)=>{
    if(f){validate(f);f.updatedAt=Date.now();}
    request("toolpkg_workflows",{op:"write",revision:data.revision,flows:data.flows});
    return f && result(copy(f));
  };
  const patch=(items,patches,key)=>{
    for(const p of array(patches)){
      const id=p.id || p[key]?.id;
      const i=items.findIndex(it=>it.id===id);
      if(p.op==="add"){check(object(p[key]),"Missing new item");items.push(copy(p[key]));}
      else {
        check(i>=0,"Missing patch target");
        if(p.op==="remove" || p.op==="delete")items.splice(i,1);
        else {check(p.op==="update" && object(p[key]),"Unknown patch");items[i]={...items[i],...p[key],id};}
      }
    }
  };
  function update(id,updates={},isPatch=false) {
    const data=read(), f=detail(data,id);
    check(object(updates),"Updates required");
    for(const key of Object.keys(updates)) {
      if(fields.includes(key)) f[key]=copy(updates[key]);
      else check(isPatch && ["node_patches","connection_patches"].includes(key),"Unsupported workflow update");
    }
    if(isPatch) {
      patch(f.nodes,updates.node_patches,"node");
      patch(f.connections,updates.connection_patches,"connection");
    }
    return save(data,f);
  }
  function compare(a,b,op){
    switch (op) {
      case "EQ":return String(a)===String(b);
      case "NE":return String(a)!==String(b);
      case "GT":return Number(a)>Number(b);
      case "GTE":return Number(a)>=Number(b);
      case "LT":return Number(a)<Number(b);
      case "LTE":return Number(a)<=Number(b);
      case "CONTAINS":return String(a).includes(String(b));
      case "NOT_CONTAINS":return !String(a).includes(String(b));
      case "IN":return String(b).includes(String(a));
      case "NOT_IN":return !String(b).includes(String(a));
      default:throw Error("Unknown operator");
    }
  }
  async function trigger(id){
    const data=read(), f=detail(data,id), {ordered,parents}=validate(f);
    check(f.enabled,"Workflow is disabled");
    const reachable=new Set(ordered.filter(node=>node.type==="trigger" && (node.triggerType ?? "manual")==="manual").map(node=>node.id));
    check(reachable.size,"Workflow has no manual trigger");
    for (const node of ordered) {
      if (f.connections.some(edge=>edge.targetNodeId===node.id && reachable.has(edge.sourceNodeId))) reachable.add(node.id);
    }
    for (const node of [...ordered].reverse()) {
      if (reachable.has(node.id)) for (const source of parents.get(node.id)) reachable.add(source);
    }
    const values=new Map();
    const get=v=>{
      if(!object(v))return v;
      const ref=reference(v);
      if(!ref)return v.value;
      check(values.has(ref),"Missing node output");
      return values.get(ref);
    };
    let output=null;
    try{
      for(const node of ordered){
        if (!reachable.has(node.id)) continue;
        const incoming=f.connections.filter(e=>e.targetNodeId===node.id);
        if(incoming.length && !incoming.some(e=>{
          if(!values.has(e.sourceNodeId))return false;
          const cond=e.condition;
          if(!cond || ["success","ok","on_success"].includes(cond))return true;
          check(["true","false"].includes(cond),"Unsupported edge condition");
          return String(values.get(e.sourceNodeId))===cond;
        })) continue;
        switch(node.type){
          case "trigger":output={};break;
          case "condition":output=compare(get(node.left),get(node.right),node.operator);break;
          case "logic":{
            const inputs=[node.left,...array(node.others)].map(v=>get(v)).map(v=>v===true || v==="true");
            check(["AND","OR"].includes(node.operator),"Unsupported logic operator");
            output=node.operator==="AND"?inputs.every(Boolean):inputs.some(Boolean);break;
          }
          case "extract":{
            const src=get(node.source);
            const mode=String(node.mode || "").toUpperCase();
            if (mode==="CONCAT") output=[src,...array(node.others).map(get)].map(v=>v==null?"":plain(v)).join("");
            else if (mode==="SUB" || mode==="SUBSTRING") {
              const text=src==null?"":plain(src), start=node.startIndex ?? 0;
              output=!text || start<0 || start>text.length ? node.defaultValue :
                text.slice(start,node.length==null || node.length<0 ? undefined : start+node.length);
            }
            else if(node.useFixed)output=node.fixedValue;
            else {
              check(mode==="JSON" || mode==="JSON_PATH","Unsupported extractor");
              output=String(node.expression || "").replace(/^\$\.?/,"").split(".").filter(Boolean)
                .reduce((v,k)=>own(v,k)?v[k]:undefined,parseText(src)) ?? node.defaultValue;
            }
            break;
          }
          case "execute":{
            const args=Object.fromEntries(Object.entries(node.actionConfig || {}).map(([k,v])=>[k,get(v)]));
            const tool=node.actionType==="tool"?args.toolName:node.actionType;
            check(typeof tool==="string" && tool && !/workflow/i.test(tool),"Invalid action");
            output=await callHostTool(tool,node.actionType==="tool"?parseText(args.params || {}):args);
            break;
          }
        }
        values.set(node.id,output);
      }
    }catch(e){
      try {
        request("toolpkg_workflows",{op:"record",id,success:false});
      } catch (recordError) {
        console.warn("Workflow result could not be recorded");
      }
      throw e;
    }
    request("toolpkg_workflows",{op:"record",id,success:true});
    return plain(output);
  }
  return Object.freeze({
    async getAll(){
      const workflows=read().flows.map(({nodes,connections,...meta})=>meta);
      return result({workflows,totalCount:workflows.length});
    },
    async get(id){return result(detail(read(),id));},
    async create(name,description="",nodes=[],connections=[],enabled=true){
      const data=read(), f={id:uid(),name,description,nodes:array(nodes),connections:array(connections),enabled,
        createdAt:Date.now(),successfulExecutions:0,failedExecutions:0,totalExecutions:0};
      data.flows.push(f);return save(data,f);
    },
    async update(id,changes){return update(id,changes);},
    async patch(id,changes){return update(id,changes,true);},
    async setEnabled(id,enabled){return update(id,{enabled});},
    async enable(id){return update(id,{enabled:true});},
    async disable(id){return update(id,{enabled:false});},
    async delete(id){
      const data=read();detail(data,id);data.flows=data.flows.filter(f=>f.id!==id);save(data);return id;
    }, trigger
  });
})();
