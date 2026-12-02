"""Vapor App —— 用 Python 写 Android 应用的轻框架。

响应式 Python API 是核心卖点，图形交给 rust_widgets。

    from vapor import ref, computed, watch
    from vapor import App, Column, Row, Label, Button, TextInput, List
"""

from __future__ import annotations

from .core import ref, computed, watch, effect
from .widgets import Widget, Column, Row, Label, Button, TextInput, List, bind
from .app import App

__version__ = "0.1.0"

__all__ = [
    "ref", "computed", "watch", "effect",
    "App", "Widget", "Column", "Row", "Label", "Button", "TextInput", "List", "bind",
    "__version__",
]
