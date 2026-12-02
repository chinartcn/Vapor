//! vapor-bridge —— Python 与 rust_widgets 之间的薄桥接层。
//!
//! 铁律：这里不实现任何业务逻辑，不持有应用状态，不写一行像素操作。
//! 只做两件事：
//!   1. 接收 Python 传来的控件树 JSON，转成 rust_widgets 控件并显示
//!   2. 把控件事件转发回 Python 回调
//!
//! 应用状态全在 Python 的 `vapor.core` 里；图形全在 rust_widgets 里。
//! 这一层只是中间的皮。

use pyo3::prelude::*;
use pyo3::types::PyDict;
use serde::Deserialize;
use std::sync::Mutex;

/// 控件树节点（与 Python widgets.py 的 render() 输出对应）
#[derive(Debug, Deserialize, Clone)]
struct Node {
    kind: String,
    #[serde(default)]
    text: Option<String>,
    #[serde(default)]
    children: Vec<Node>,
    // 其他属性按需扩展；骨架阶段只处理结构与文本
}

static TREE: Mutex<Option<Node>> = Mutex::new(None);

/// Python 调用：提交控件树，触发重建界面。
#[pyfunction]
fn set_tree(_py: Python, title: &str, tree_json: &str) -> PyResult<()> {
    let node: Node = serde_json::from_str(tree_json)
        .map_err(|e| pyo3::exceptions::PyValueError::new_err(e.to_string()))?;
    {
        let mut guard = TREE.lock().unwrap();
        *guard = Some(node.clone());
    }
    // TODO(骨架): 把 node 树映射为 rust_widgets 控件树并 set_widget_geometry。
    // 这里刻意不实现——图形归 rust_widgets，接入点在 PoC 通过后填充。
    let _ = title;
    Ok(())
}

/// Python 调用：启动事件循环。
#[pyfunction]
fn run(py: Python, dispatch: PyObject) -> PyResult<()> {
    // TODO(骨架): 启动 rust_widgets 事件循环，把控件事件通过 dispatch 回调 Python。
    // 骨架阶段直接返回，让纯 Python 侧能验证逻辑。
    let _ = (py, dispatch);
    Ok(())
}

#[pymodule]
fn _bridge(m: &Bound<'_, PyModule>) -> PyResult<()> {
    m.add_function(wrap_pyfunction!(set_tree, m)?)?;
    m.add_function(wrap_pyfunction!(run, m)?)?;
    Ok(())
}
