// PolyPerf slice: stands in for Microsoft.DotNet.XUnitExtensions' [OuterLoop] trait (dotnet/runtime test infra).
namespace Xunit
{
    [System.AttributeUsage(System.AttributeTargets.Method | System.AttributeTargets.Class, AllowMultiple = true)]
    internal sealed class OuterLoopAttribute : System.Attribute
    {
        public OuterLoopAttribute() { }
        public OuterLoopAttribute(string reason) { }
    }
}
