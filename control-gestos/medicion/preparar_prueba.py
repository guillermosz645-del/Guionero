# Hace la foto y los numeros de referencia para GazeNetTest a partir del paquete gazefollower.
import sys,unittest.mock,pathlib
sys.modules['MNN']=unittest.mock.MagicMock()
import cv2,numpy as np,mediapipe as mp,onnxruntime as ort,gazefollower
from gazefollower.face_alignment import MediaPipeFaceAlignment
from gazefollower.misc import clip_patch
im=cv2.imread(str(pathlib.Path(gazefollower.__file__).parent/'res/image/frame.jpg')); al=MediaPipeFaceAlignment(enable_filter=False)
f=al.detect(0,im); rgb=cv2.cvtColor(im,cv2.COLOR_BGR2RGB); assert f.can_gaze_estimation
c=[clip_patch(rgb,r) for r in(f.face_rect,f.left_rect,f.right_rect)]; r=lambda x,n:cv2.resize(x,(n,n)).astype(np.float32)/255; t=lambda x:x.transpose(2,0,1)[None].copy(); R=[]
for q in(f.face_rect,f.left_rect,f.right_rect): R+=[q[2]/f.img_w,q[3]/f.img_h,q[0]/f.img_w,q[1]/f.img_h]
o=ort.InferenceSession('app/src/main/assets/gaze.onnx').run(None,{'face':t(r(c[0],224)),'left':t(r(c[1],112)),'right':t(r(c[2],112)[:,::-1]),'rect':np.array([R],np.float32)})[0][0]
l=al.landmarker.detect(mp.Image(image_format=mp.ImageFormat.SRGB,data=rgb)).face_landmarks[0]
d=pathlib.Path('app/src/androidTest/assets'); d.mkdir(parents=True,exist_ok=True); cv2.imwrite(str(d/'frame.png'),im)
(d/'puntos.txt').write_text(' '.join('%.3f %.3f'%(a.x*f.img_w,a.y*f.img_h) for a in l)+' %f %f'%(o[0],o[1])); print('referencia',im.shape,o[:4],R)
