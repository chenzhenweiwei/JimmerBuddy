# 生成代码

Jimmer使用`apt`/`ksp`生成代码，但是它需要在编译时。所以，你需要运行`clean`和`build`(Gradle)或`compile`(Maven)来生成代码。如果你的项目非常大，它将花费很长时间来生成代码。

JimmerBuddy解决了这个问题，当你改变源代码时，自动生成代码。

## 配置

您需要在您的项目中配置`apt`或`ksp`。例如，如果您使用`ksp`，您需要在`build.gradle.kts`中添加以下配置：

```kts
ksp {
    arg("jimmer.dto.mutable", "true")
}
```

如果您使用`apt`，您需要在`build.gradle.kts`中添加以下配置：

```kts
tasks.withType<JavaCompile> {
    options.compilerArgs.add("-Ajimmer.dto.mutable=true")
}
```

## 使用项目的 Jimmer 版本

升级插件后请重新同步 Gradle 项目。JimmerBuddy 按模块和源集读取已导入的处理器配置。Java 项目也可以使用 IDEA 注解处理设置中的处理器路径。同一模块的运行库、处理器和 DTO 编译器应保持版本一致。

在受信任的项目中，插件默认使用经过校验的项目处理器。初始校验清单包含 Maven Central 上从 `0.9.119` 到 `0.12.7` 的 31 个正式版本。清单用于核验 JAR，具体功能还取决于 IDE 导入的配置与处理器接口。

出现以下情况时，插件会跳过相应的生成任务并保留已有文件。

- 项目依赖版本冲突，或缺少处理器依赖。
- JAR 未列入校验清单，或内容与官方发行包不同。
- 无法为 DTO 文件确定唯一的处理器。

可查看 JimmerBuddy 日志，检查构建配置后重新同步。在 **设置 → JimmerBuddy** 中关闭“使用项目中经过校验的 Jimmer 处理器”后，只有与插件内置版本一致的项目才能使用内置生成器。其他项目仍可使用自身的构建命令生成代码。

## 什么时候生成代码？

当你改变源代码时，然后等待2秒生成代码。
