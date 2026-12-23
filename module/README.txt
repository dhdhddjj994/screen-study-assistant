将本目录打包为 zip 后，用 Magisk / KernelSU / APatch 刷入即可。
模块只提供 daemon.conf.example 与启动脚本；守护进程二进制由应用动态部署，
如需开机自启，请自行将 stealth_daemon 放入本目录并配置 daemon.conf（ENABLE=1）。

模块同时加载 sepolicy.rule：允许 root 域与 SurfaceFlinger 通信，用于无痕浮层。
部分 ROM 会额外收紧 SELinux，如果无痕模式仍报连接失败，请提供 logcat 中的
avc: denied 行以便补充规则。
