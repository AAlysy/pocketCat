import pickle,torch,onnx,numpy as np,onnxruntime as o
from fit import fit,A,B
net=fit([A,B,B],ep=22,seed=1);torch.save(net.state_dict(),'final.pt')
x=torch.randn(1,16,96);torch.onnx.export(net,(x,),'hey_pixel.onnx',input_names=['x'],output_names=['p'],opset_version=17,dynamo=False)
m=onnx.load('hey_pixel.onnx');onnx.checker.check_model(m);s=o.InferenceSession('hey_pixel.onnx')
print(float(net(x)),s.run(None,{'x':x.numpy()})[0],m.ir_version,m.opset_import[0].version)
