"""GLiNER for phones ("phone-ner"): MatMul weights 8 bits, token embeddings 4 bits (GatherBlockQuantized), blocks of 32,
activations FP32, weights as external data (onnxruntime maps them instead of copying).
Usage: python gliner-quantize.py model.onnx out/model.onnx   (the FP32 export of onnx-community/gliner_multi_pii-v1;
needs onnx, onnx_ir, onnxruntime). Then zip out/model.onnx, out/model.onnx.data and the model's tokenizer.json.
"""
import sys
import onnx
from onnxruntime.quantization.matmul_nbits_quantizer import MatMulNBitsQuantizer
src, dst = sys.argv[1], sys.argv[2]
model = onnx.load(src)
q = MatMulNBitsQuantizer(model, bits=8, block_size=32, is_symmetric=True, op_types_to_quantize=("MatMul",))
q.process()
q = MatMulNBitsQuantizer(q.model.model, bits=4, block_size=32, is_symmetric=True, op_types_to_quantize=("Gather",),
                         quant_axes=(("Gather", 1),))
q.process()
# The quantizer raises the ONNX opset to 21, where ReduceMean's axes are an input: keep the model's own opset (the
# new operators are in the com.microsoft domain).
for o in q.model.model.opset_import:
    if o.domain in ("", "ai.onnx"):
        o.version = 14
q.model.save_model_to_file(dst, use_external_data_format=True)
print("ok", dst)
