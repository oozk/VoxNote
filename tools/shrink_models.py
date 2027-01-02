#!/usr/bin/env python3
"""Stores the weights of an ONNX model as 16-bit numbers: half the size in the app. ONNX Runtime turns them back into
32-bit numbers when it loads the model, so it computes as before. Usage: shrink_models.py IN.onnx OUT.onnx"""
import sys
import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

model = onnx.load(sys.argv[1])
graph = model.graph
casts = []
for t in list(graph.initializer):
    if t.data_type != TensorProto.FLOAT:
        continue
    x = numpy_helper.to_array(t)
    if x.size < 256 or np.abs(x).max() > 65000:
        continue
    half = numpy_helper.from_array(x.astype(np.float16), t.name + "_16")
    casts.append(helper.make_node("Cast", [half.name], [t.name], to=TensorProto.FLOAT, name=t.name + "_cast"))
    graph.initializer.remove(t)
    graph.initializer.append(half)
    for i in [i for i in graph.input if i.name == t.name]:
        graph.input.remove(i)
for c in reversed(casts):
    graph.node.insert(0, c)
onnx.checker.check_model(model)
onnx.save(model, sys.argv[2])
