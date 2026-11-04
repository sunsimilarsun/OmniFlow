# 当前架构入口：九个独立 APK

产品边界见[产品总纲](product/PRODUCT_OVERVIEW.md)，详细技术约束见[独立应用架构规范](OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md)。Search、Browser、Media、Notes、Todo、RSS、AI、Home、Actions独立安装、拥有数据和生命周期，无必装宿主；只共享编译时无状态库/合同，运行期可选协作走明确、版本化IPC。

当前优先Search，工程 `apps/search/`；其他八个独立APK及完整业务IPC不由历史模块源码推断完成。[当前状态证据](product/SEARCH_STATUS.md)与[权限入口规范](product/SEARCH_ACCESS_SPEC.md)分别说明实现及边界。

旧Core + ZIP、Split、共享运行宿主、旧数据迁移路线均为历史；本页不再嵌套多份“当前架构”。[整合前架构全文与历史图](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/docs/ARCHITECTURE.md)保留追溯，不删除相应源码。
