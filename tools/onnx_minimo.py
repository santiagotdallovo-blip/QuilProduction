"""Gera um modelo ONNX mínimo (Y = MatMul(X, W) + B) escrevendo o protobuf à mão, sem a biblioteca onnx.
Com X = [[1, 1, 1]] o resultado esperado é Y = [[9.5, 11.5]]. Uso: python tools/onnx_minimo.py  (imprime base64)."""
import base64
import struct


def varint(n: int) -> bytes:
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def num(field: int, value: int) -> bytes:
    return varint(field << 3) + varint(value)


def blob(field: int, data) -> bytes:
    data = data.encode() if isinstance(data, str) else data
    return varint((field << 3) | 2) + varint(len(data)) + data


def tensor(name, dims, values):
    out = b"".join(num(1, d) for d in dims) + num(2, 1)  # data_type 1 = float
    return out + blob(8, name) + blob(9, struct.pack(f"<{len(values)}f", *values))


def value_info(name, dims):
    shape = b"".join(blob(1, num(1, d)) for d in dims)
    tensor_type = num(1, 1) + blob(2, shape)
    return blob(1, name) + blob(2, blob(1, tensor_type))


def node(op, inputs, outputs, name):
    return b"".join(blob(1, i) for i in inputs) + b"".join(blob(2, o) for o in outputs) + blob(3, name) + blob(4, op)


def model() -> bytes:
    graph = (
        blob(1, node("MatMul", ["X", "W"], ["XW"], "mul"))
        + blob(1, node("Add", ["XW", "B"], ["Y"], "soma"))
        + blob(2, "quil-minimo")
        + blob(5, tensor("W", [3, 2], [1, 2, 3, 4, 5, 6]))
        + blob(5, tensor("B", [2], [0.5, -0.5]))
        + blob(11, value_info("X", [1, 3]))
        + blob(12, value_info("Y", [1, 2]))
    )
    return num(1, 8) + blob(2, "quil") + blob(7, graph) + blob(8, blob(1, "") + num(2, 13))


if __name__ == "__main__":
    print(base64.b64encode(model()).decode())
