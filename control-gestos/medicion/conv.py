# Traduce base.mnn (GazeFollower, CC BY-NC-SA 4.0) a ONNX con formas fijas.
import fb,json,numpy as np,onnx,onnxruntime as ort,sys
from onnx import helper as H,numpy_helper as N,TensorProto as T
j=json.load(open('base.json')); ops=j['oplists']; names=j['tensorName']
C=fb.convs()
val={}; const={}; nodes=[]; inits=[]; inputs=[]; seen=set()
rng=np.random.RandomState(0)
def nm(i): return 't%d'%i
def ensure(i):
    if const[i] and i not in seen:
        seen.add(i); inits.append(N.from_array(np.asarray(val[i]),nm(i)))
    return nm(i)
def emit(op,ins,outi,extra=(),**attr):
    ex=[]
    for k,e in enumerate(extra):
        n='%s_x%d'%(nm(outi),k); inits.append(N.from_array(e,n)); ex.append((n,e))
    node=H.make_node(op,[ensure(i) for i in ins]+[n for n,_ in ex],[nm(outi)],**attr); nodes.append(node)
    fi=[H.make_tensor_value_info(nm(i),T.FLOAT,val[i].shape) for i in dict.fromkeys(ins)]
    g=H.make_graph([node],'g',fi,[H.make_tensor_value_info(nm(outi),T.FLOAT,None)],[N.from_array(e,n) for n,e in ex])
    m=H.make_model(g,opset_imports=[H.make_opsetid('',13)]); m.ir_version=8
    s=ort.InferenceSession(m.SerializeToString(),providers=['CPUExecutionProvider'])
    val[outi]=s.run(None,{nm(i):val[i].astype(np.float32) for i in ins})[0]; const[outi]=False
B={'MOD':('Mod',np.mod),'FLOORMOD':('Mod',np.mod),'FLOORDIV':('Div',np.floor_divide),'GREATER':('Greater',np.greater),'ADD':('Add',np.add),'SUB':('Sub',np.subtract),'MUL':('Mul',np.multiply),'REALDIV':('Div',np.true_divide),'DIV':('Div',np.true_divide),'MAXIMUM':('Max',np.maximum),'MINIMUM':('Min',np.minimum)}
for o in ops:
    t=o['type']; I=o.get('inputIndexes',[]); O=o['outputIndexes'][0]; m=o.get('main',{}) or {}
    c=all(const[i] for i in I)
    if t=='Input':
        val[O]=rng.rand(*m['dims']).astype(np.float32); const[O]=False; inputs.append((O,o['name'],m['dims'])); continue
    if t=='Const':
        k=[k for k in ('float32s','int32s') if k in m]; a=np.array(m[k[0]],np.float32 if k[0]=='float32s' else np.int64).reshape(m.get('dims',[])); val[O]=a; const[O]=True; continue
    if t=='Shape': val[O]=np.array(val[I[0]].shape,np.int64); const[O]=True; continue
    if t=='Rank': val[O]=np.array(val[I[0]].ndim,np.int64); const[O]=True; continue
    if t=='ConvertTensor': emit('Identity',I,O) if not c else (val.__setitem__(O,val[I[0]]),const.__setitem__(O,True)); continue
    if t=='BinaryOp':
        n,f=B[m['opType']]
        if c: val[O]=f(val[I[0]],val[I[1]]); const[O]=True
        else:
            for i in I:
                if const[i] and val[i].dtype!=np.float32: val[i]=val[i].astype(np.float32)
            act=m.get('activationType',0); assert act in (0,1); q=200000+O if act else O
            emit(n,I,q)
            if act: emit('Relu',[q],O)
        continue
    if t in('Unsqueeze','Squeeze'):
        x=val[I[0]]; d=m.get('squeezeDims'); 
        y=np.expand_dims(x,tuple(d)) if t=='Unsqueeze' else np.squeeze(x,tuple(d) if d else None)
        if c: val[O]=y; const[O]=True
        else: emit('Reshape',I,O,[np.array(y.shape,np.int64)])
        continue
    if t=='Reshape':
        sh=np.array(val[I[1]] if len(I)>1 else m['dims'],np.int64).ravel()
        sh=np.array([val[I[0]].shape[k] if s==0 else s for k,s in enumerate(sh)],np.int64)
        if c: val[O]=val[I[0]].reshape(sh); const[O]=True
        else: emit('Reshape',I[:1],O,[np.array(val[I[0]].reshape(sh).shape,np.int64)])
        continue
    if t=='SliceTf':
        x=val[I[0]]; b=np.ravel(val[I[1]]); z=np.ravel(val[I[2]]); e=[x.shape[k] if z[k]==-1 else b[k]+z[k] for k in range(len(b))]
        if c: val[O]=x[tuple(slice(int(p),int(q)) for p,q in zip(b,e))]; const[O]=True
        else: emit('Slice',I[:1],O,[np.array(b,np.int64),np.array(e,np.int64)])
        continue
    if t=='StridedSlice':
        assert c; x=val[I[0]]; b,e,s=[np.ravel(val[i]) for i in I[1:4]]
        bm,em,sm=m['beginMask'],m['endMask'],m['shrinkAxisMask']
        val[O]=x[tuple(int(b[k]) if sm>>k&1 else slice(None if bm>>k&1 else int(b[k]),None if em>>k&1 else int(e[k]),int(s[k])) for k in range(len(b)))]; const[O]=True; continue
    if t=='GatherV2':
        ax=int(np.ravel(val[I[2]])[0]) if len(I)>2 else 0; y=np.take(val[I[0]],np.asarray(val[I[1]]).astype(np.int64),axis=ax)
        if c: val[O]=y; const[O]=True
        else:
            idx=np.asarray(val[I[1]]).astype(np.int64); assert const[I[1]]; emit('Gather',I[:1],O,[idx],axis=ax)
        continue
    if t=='Concat':
        if c: val[O]=np.concatenate([np.atleast_1d(val[i]) for i in I],m['axis']); const[O]=True
        else: emit('Concat',I,O,axis=m['axis'])
        continue
    if t=='Convolution':
        k=m['common']; g=k.get('group',1); oc,ic=k['outputCount'],val[I[0]].shape[1]
        tb=C[o['name']]; bias=np.array(fb.vec(tb,2,'<f4'),np.float32)
        if 'quanParameter' in m:
            w=np.zeros(m['quanParameter']['weightSize'],np.float32); w[m['quanParameter']['index']]=fb.vec(fb.ind(fb.f(tb,3)),1,'<f4')
        else: w=np.array(fb.vec(tb,1,'<f4'),np.float32)
        w=w.reshape(oc,ic//g,k['kernelY'],k['kernelX'])
        p=k.get('pads') or [k['padY'],k['padX']]*2
        act=k.get('relu') or k.get('relu6'); q=100000+O if act else O
        emit('Conv',I,q,[w,bias],group=g,kernel_shape=[k['kernelY'],k['kernelX']],strides=[k['strideY'],k['strideX']],dilations=[k['dilateY'],k['dilateX']],pads=p)
        if k.get('relu6'): emit('Clip',[q],O,[np.array(0,np.float32),np.array(6,np.float32)])
        elif act: emit('Relu',[q],O)
        continue
    if t=='ReLU':
        s=m.get('slope',0); emit('LeakyRelu',I,O,alpha=s) if s else emit('Relu',I,O); continue
    if t=='UnaryOp': emit({'SIGMOID':'Sigmoid','SQRT':'Sqrt','EXP':'Exp','NEG':'Neg'}[m['opType']],I,O); continue
    if t=='Pooling':
        if m.get('isGlobal'): emit('GlobalAveragePool',I,O)
        else: emit('MaxPool' if m['type']=='MAXPOOL' else 'AveragePool',I,O,kernel_shape=[m['kernelY'],m['kernelX']],strides=[m['strideY'],m['strideX']],pads=m.get('pads') or [m['padY'],m['padX']]*2,ceil_mode=int(m.get('ceilModel',False)))
        continue
    if t=='Pooling3D': assert m['isGlobal'] and m['type']=='AVEPOOL'; emit('GlobalAveragePool',I,O); continue
    raise Exception(t)
out=names.index('output_0'); nodes.append(H.make_node('Identity',[nm(out)],['output']))
rn={nm(i):n for i,n,_ in inputs}
for n in nodes:
    for k,x in enumerate(n.input):
        if x in rn: n.input[k]=rn[x]
g=H.make_graph(nodes,'gaze',[H.make_tensor_value_info(n,T.FLOAT,d) for _,n,d in inputs],[H.make_tensor_value_info('output',T.FLOAT,val[out].shape)],inits)
m=H.make_model(g,opset_imports=[H.make_opsetid('',13)]); m.ir_version=8; onnx.checker.check_model(m); onnx.save(m,'raw.onnx')
so=ort.SessionOptions(); so.graph_optimization_level=ort.GraphOptimizationLevel.ORT_ENABLE_BASIC; so.optimized_model_filepath='gaze.onnx'; ort.InferenceSession('raw.onnx',so); q=onnx.load('gaze.onnx'); [setattr(n,'name','n%d'%i) for i,n in enumerate(q.graph.node)]; onnx.save(q,'gaze.onnx')
print([(n,d) for _,n,d in inputs],val[out].shape,len(onnx.load('gaze.onnx').graph.node),'nodos')
