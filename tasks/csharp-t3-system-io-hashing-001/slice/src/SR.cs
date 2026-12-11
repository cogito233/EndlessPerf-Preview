// PolyPerf slice: replaces the resource class that dotnet/runtime generates from Resources/Strings.resx.
namespace System
{
    internal static class SR
    {
        internal const string Argument_DestinationTooShort = "Destination is too short.";
        internal const string NotSupported_GetHashCode = "The GetHashCode method is not supported on this object. Use GetCurrentHash or GetHashAndReset to retrieve the hash code computed by this object.";
    }
}
