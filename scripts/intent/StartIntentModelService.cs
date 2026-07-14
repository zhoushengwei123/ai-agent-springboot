using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Windows.Forms;

/// <summary>
/// Windows launcher for the local intent classification inference service.
///
/// This executable intentionally does not bundle Python, PyTorch, Transformers, or the trained model.
/// Bundling the full deep-learning runtime would create a very large and brittle executable; for this
/// project, a launcher is the safer production-like shape because it keeps the model artifact, Python
/// environment, and Java backend integration independently replaceable.
///
/// Runtime contract:
/// 1. The trained model already exists under models/intent/intent-cls-v0.3-bert-gpu.
/// 2. The Python environment D:\anaconda3\envs\maple contains FastAPI, Uvicorn, Torch, and Transformers.
/// 3. The service listens on http://127.0.0.1:18081 and exposes /health.
/// </summary>
internal static class StartIntentModelService
{
    private const string ProjectDir = @"C:\Users\dev\Documents\New project\ai-agent-springboot";
    private const string PythonExe = @"D:\anaconda3\envs\maple\python.exe";
    private const string HealthUrl = "http://127.0.0.1:18081/health";

    [STAThread]
    private static void Main()
    {
        string scriptPath = Path.Combine(ProjectDir, @"scripts\intent\intent_inference_service.py");
        string modelDir = Path.Combine(ProjectDir, @"models\intent\intent-cls-v0.3-bert-gpu");
        string logPath = Path.Combine(ProjectDir, @"logs\intent-model-service.log");

        try
        {
            // 第 1 步：启动前先做文件检查，避免双击 EXE 后静默失败。
            // 这里检查的是稳定的运行时契约：Python 解释器、服务脚本、训练好的模型权重。
            string missing = FindMissingRuntimeDependency(scriptPath, modelDir);
            if (!string.IsNullOrWhiteSpace(missing))
            {
                Show("意图模型服务启动失败", missing);
                return;
            }

            // 第 2 步：如果端口上的服务已经健康，直接返回。
            // 这样用户重复双击 EXE 不会启动多个 Python 进程抢占同一个端口。
            if (IsServiceHealthy())
            {
                Show("意图模型服务已在运行", "服务地址：http://127.0.0.1:18081\n健康检查：http://127.0.0.1:18081/health");
                return;
            }

            Directory.CreateDirectory(Path.GetDirectoryName(logPath));
            AppendLogHeader(logPath);

            // 第 3 步：通过 cmd.exe 做后台启动和日志重定向。
            // ProcessStartInfo 自身不能在父进程退出后继续安全地异步转储日志；交给 cmd 的重定向更简单稳定。
            string command = string.Format(
                "/c \"\"{0}\" \"{1}\" --model-dir \"{2}\" --host 127.0.0.1 --port 18081 >> \"{3}\" 2>&1\"",
                PythonExe,
                scriptPath,
                modelDir,
                logPath);

            var processStartInfo = new ProcessStartInfo("cmd.exe", command)
            {
                WorkingDirectory = ProjectDir,
                UseShellExecute = false,
                CreateNoWindow = true
            };

            Process.Start(processStartInfo);

            // 第 4 步：等待服务真正 ready 再提示成功。
            // FastAPI/Uvicorn 启动和 Transformers 加载模型都需要时间，尤其第一次加载 GPU 权重时不能只看进程是否存在。
            for (int i = 0; i < 60; i++)
            {
                Thread.Sleep(500);
                if (IsServiceHealthy())
                {
                    Show("意图模型服务启动成功", "服务地址：http://127.0.0.1:18081\n健康检查：http://127.0.0.1:18081/health\n日志文件：" + logPath);
                    return;
                }
            }

            Show("意图模型服务启动中或启动失败", "30 秒内健康检查未通过。\n请查看日志文件：" + logPath);
        }
        catch (Exception ex)
        {
            Show("意图模型服务启动异常", ex.Message);
        }
    }

    /// <summary>
    /// 检查启动器依赖的本地运行时文件。
    /// 返回空字符串表示依赖完整；返回非空文本表示缺失项及处理建议。
    /// </summary>
    private static string FindMissingRuntimeDependency(string scriptPath, string modelDir)
    {
        var builder = new StringBuilder();

        if (!File.Exists(PythonExe))
        {
            builder.AppendLine("缺少 Python 解释器：" + PythonExe);
        }

        if (!File.Exists(scriptPath))
        {
            builder.AppendLine("缺少推理服务脚本：" + scriptPath);
        }

        if (!Directory.Exists(modelDir))
        {
            builder.AppendLine("缺少模型目录：" + modelDir);
        }
        else if (!File.Exists(Path.Combine(modelDir, "model.safetensors")))
        {
            builder.AppendLine("缺少模型权重：" + Path.Combine(modelDir, "model.safetensors"));
        }

        return builder.ToString();
    }

    /// <summary>
    /// 调用服务健康检查接口。
    /// 这里仅判断本机 18081 上的模型服务是否返回 UP，用于防止重复启动和确认启动完成。
    /// </summary>
    private static bool IsServiceHealthy()
    {
        try
        {
            using (var client = new WebClient())
            {
                client.Encoding = Encoding.UTF8;
                string response = client.DownloadString(HealthUrl);
                return response.IndexOf("\"status\":\"UP\"", StringComparison.OrdinalIgnoreCase) >= 0
                       || response.IndexOf("\"status\": \"UP\"", StringComparison.OrdinalIgnoreCase) >= 0;
            }
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// 写入一次启动分隔日志，便于用户排查这次双击之后发生了什么。
    /// </summary>
    private static void AppendLogHeader(string logPath)
    {
        File.AppendAllText(
            logPath,
            Environment.NewLine
            + "========== StartIntentModelService "
            + DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss")
            + " =========="
            + Environment.NewLine,
            Encoding.UTF8);
    }

    /// <summary>
    /// 用系统消息框反馈结果。
    /// 编译为 WinExe 后没有控制台窗口，因此必须用 MessageBox 告知用户启动状态。
    /// </summary>
    private static void Show(string title, string message)
    {
        MessageBox.Show(message, title, MessageBoxButtons.OK, MessageBoxIcon.Information);
    }
}
