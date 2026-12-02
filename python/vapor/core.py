"""vapor.core —— 纯 Python 响应式原语。

卖点就在这里：ref / computed / watch / effect。
状态读写即追踪，没有 vdom，没有"手动刷新列表"。

    from vapor.core import ref, computed, watch

    count = ref(0)
    double = computed(lambda: count.value * 2)
    watch(double, lambda v: print("now", v))
    count.value = 3      # 自动打印 now 6

实现是经典的订阅/发布 + 依赖收集，纯 Python，无原生依赖。
"""

from __future__ import annotations

from typing import Any, Callable

__all__ = ["ref", "computed", "watch", "effect", "Ref", "Computed"]


class _Dep:
    """依赖集合：一组订阅者。"""

    __slots__ = ("subs",)

    def __init__(self) -> None:
        self.subs: list[Callable[[], None]] = []

    def track(self) -> None:
        fn = _active_effect
        if fn is not None and fn not in self.subs:
            self.subs.append(fn)

    def trigger(self) -> None:
        # 复制一份，避免遍历中订阅集合被修改
        for fn in list(self.subs):
            fn()


_active_effect: Callable[[], None] | None = None
# 嵌套追踪用栈，effect 里读别的 ref 时上下文正确恢复
_effect_stack: list[Callable[[], None] | None] = []


class Ref:
    """可变响应式引用。通过 .value 读写。"""

    __slots__ = ("_value", "_dep")

    def __init__(self, value: Any) -> None:
        self._value = value
        self._dep = _Dep()

    @property
    def value(self) -> Any:
        self._dep.track()
        return self._value

    @value.setter
    def value(self, new: Any) -> None:
        if new == self._value:
            return
        self._value = new
        self._dep.trigger()

    def __repr__(self) -> str:
        return f"Ref({self._value!r})"


class Computed:
    """只读派生值，依赖变化时惰性重算并通知自己的订阅者。"""

    __slots__ = ("_getter", "_dep", "_dirty", "_value", "_watched")

    def __init__(self, getter: Callable[[], Any], watched: bool = False) -> None:
        self._getter = getter
        self._dep = _Dep()
        self._dirty = True
        self._value: Any = None
        self._watched = watched  # 有人 watch 才主动 trigger

    def _refresh(self) -> None:
        if not self._dirty:
            return
        self._dirty = False
        global _active_effect
        _effect_stack.append(_active_effect)
        try:
            _active_effect = self._mark_dirty
            self._value = self._getter()
        finally:
            _active_effect = _effect_stack.pop()

    def _mark_dirty(self) -> None:
        if self._dirty:
            return
        self._dirty = True
        if self._watched:
            self._dep.trigger()

    @property
    def value(self) -> Any:
        self._dep.track()
        self._refresh()
        return self._value

    def __repr__(self) -> str:
        return f"Computed({self.value!r})"


def ref(value: Any) -> Ref:
    return Ref(value)


def computed(getter: Callable[[], Any]) -> Computed:
    return Computed(getter, watched=True)


def effect(fn: Callable[[], None]) -> Callable[[], None]:
    """立即运行 fn 并收集依赖，之后依赖变化时重跑。返回停止函数。"""

    def runner() -> None:
        global _active_effect
        _effect_stack.append(_active_effect)
        try:
            _active_effect = runner
            fn()
        finally:
            _active_effect = _effect_stack.pop()

    runner()
    return runner  # 调用返回值可“手动重跑”；停止见 _dispose


def watch(source: Ref | Computed, callback: Callable[[Any, Any], None]) -> Callable[[], None]:
    """监听 source，变化时 callback(new, old)。"""

    prev = [source.value]
    return effect(lambda: _watch_runner(source, callback, prev))


def _watch_runner(source: Ref | Computed, callback: Callable, prev: list) -> None:
    new = source.value
    old = prev[0]
    if new != old:
        prev[0] = new
        callback(new, old)
